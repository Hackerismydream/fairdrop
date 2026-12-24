package com.fairdrop.fcfs.interfaces;

import com.fairdrop.fcfs.application.*;
import com.fairdrop.fcfs.domain.Sale;

import jakarta.annotation.PreDestroy;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Consumer;

@Component
@ConditionalOnProperty(name = "fairdrop.fcfs.schedules.enabled", matchIfMissing = true)
class FcfsSchedules {
    private final ActiveSales sales;
    private final Reconciliation reconciler;
    private final FcfsOrderWriter writer;
    private final ExecutorService pool;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private static final Logger log = LoggerFactory.getLogger(FcfsSchedules.class);

    FcfsSchedules(
            ActiveSales sales,
            Reconciliation reconciler,
            FcfsOrderWriter writer,
            @Value("${fairdrop.fcfs.schedules.threads:5}") int threads) {
        this.sales = sales;
        this.reconciler = reconciler;
        this.writer = writer;
        pool = Executors.newFixedThreadPool(threads, r -> new Thread(r, "fcfs-schedule"));
    }

    private void submit(String name, Runnable task) {
        if (running.add(name))
            pool.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (RuntimeException e) {
                            log.error("场次任务失败 {}", name, e);
                        } finally {
                            running.remove(name);
                        }
                    });
    }

    private void each(Consumer<Sale> action) {
        for (var sale : sales.all())
            try {
                action.accept(sale);
            } catch (RuntimeException e) {
                log.error("场次任务失败 {}", sale.id(), e);
            }
    }

    @Scheduled(fixedDelay = 1000)
    void refresh() {
        submit("refresh", sales::refresh);
    }

    @Scheduled(fixedDelay = 5000)
    void warm() {
        submit("warm", sales::warmOnce);
    }

    @Scheduled(fixedDelayString = "${fairdrop.fcfs.reconcile-interval:10s}")
    void reconcile() {
        submit("reconcile", () -> each(reconciler::run));
    }

    @Scheduled(fixedDelay = 10000)
    void settle() {
        submit("settle", () -> each(reconciler::settle));
    }

    @Scheduled(fixedDelay = 1000)
    void returns() {
        submit("returns", writer::returnOnce);
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }
}
