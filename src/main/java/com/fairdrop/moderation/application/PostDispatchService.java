package com.fairdrop.moderation.application;

import com.fairdrop.moderation.domain.*;

import jakarta.annotation.PreDestroy;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class PostDispatchService {
    private final PostRepository posts;
    private final PostPublisher publisher;
    private final ThrottleService throttle;
    private final ModerationProperties config;
    private final Clock clock;
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "moderation-relay-1"));
    // 一批用一个发送线程。允许一批重投越过卡住的旧发送，满载时直接退避。
    private final ExecutorService sender = new ThreadPoolExecutor(
            0, 2, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            r -> { Thread t = new Thread(r, "moderation-publish"); t.setDaemon(true); return t; });
    private final AtomicBoolean busy = new AtomicBoolean();

    public PostDispatchService(
            PostRepository posts,
            PostPublisher publisher,
            ThrottleService throttle,
            ModerationProperties config,
            Clock clock) {
        this.posts = posts;
        this.publisher = publisher;
        this.throttle = throttle;
        this.config = config;
        this.clock = clock;
    }

    public void schedule() {
        if (busy.compareAndSet(false, true))
            worker.execute(
                    () -> {
                        try {
                            dispatchDue();
                        } catch (RuntimeException e) {
                            LoggerFactory.getLogger(getClass())
                                    .warn("转发失败 {}", e.getClass().getSimpleName());
                        } finally {
                            busy.set(false);
                        }
                    });
    }

    public void dispatchDue() {
        var relay = config.relay();
        var now = LocalDateTime.now(clock);
        var due =
                posts.due(
                        now, throttle.state().sensitive() ? relay.sensitiveBatch() : relay.batch());
        long end = System.nanoTime() + relay.confirmTimeout().toNanos();
        var sent = new LinkedHashMap<PostRepository.Dispatch, CompletableFuture<Boolean>>();
        if (due.isEmpty()) return;
        for (var p : due) sent.put(p, new CompletableFuture<>());
        try {
            sender.execute(() -> {
                for (var entry : sent.entrySet()) {
                    if (System.nanoTime() - end >= 0) break;
                    var p = entry.getKey();
                    var result = entry.getValue();
                    try {
                        publisher.send(p.id(), p.dispatchCount() + 1, end).whenComplete((ack, error) ->
                                result.complete(error == null && Boolean.TRUE.equals(ack)
                                        && System.nanoTime() - end < 0));
                    } catch (RuntimeException e) {
                        result.complete(false);
                    }
                }
            });
        } catch (RejectedExecutionException saturated) {
            sent.values().forEach(result -> result.complete(false));
        }
        int failed = 0;
        for (var entry : sent.entrySet()) {
            boolean ack = false;
            try {
                ack =
                        entry.getValue()
                                .get(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException | ExecutionException ignored) {
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            var at = LocalDateTime.now(clock);
            posts.dispatched(entry.getKey(), at, ack ? null : at.plus(relay.retryBackoff()));
            if (!ack) failed++;
        }
        if (failed > 0) LoggerFactory.getLogger(getClass()).warn("本批有 {} 条审核消息未获确认", failed);
    }

    @PreDestroy
    void close() {
        worker.shutdownNow();
        sender.shutdownNow();
    }
}
