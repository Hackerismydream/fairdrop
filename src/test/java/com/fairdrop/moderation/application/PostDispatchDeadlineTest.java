package com.fairdrop.moderation.application;

import static org.mockito.Mockito.*;

import com.fairdrop.moderation.domain.PostPublisher;
import com.fairdrop.moderation.domain.PostRepository;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PostDispatchDeadlineTest {
    @Test
    void retryCanFinishWhileFirstSendIsBlockedAndLateConfirmCannotWrite() throws Exception {
        var posts = mock(PostRepository.class);
        var config = mock(ModerationProperties.class);
        when(config.relay()).thenReturn(new ModerationProperties.Relay(Duration.ZERO, 2, 1,
                Duration.ofMillis(180), Duration.ofSeconds(2)));
        var throttle = mock(ThrottleService.class);
        when(throttle.state()).thenReturn(new ThrottleService.State("NORMAL", 1, 1, null));
        var row = new PostRepository.Dispatch(1, 0, LocalDateTime.MIN);
        when(posts.due(any(), anyInt())).thenReturn(List.of(row));
        var attempts = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CompletableFuture<Boolean>();
        var oldConfirm = new CompletableFuture<Boolean>();
        var retryWritten = new CountDownLatch(1);
        doAnswer(i -> { retryWritten.countDown(); return null; }).when(posts)
                .dispatched(eq(row), any(), isNotNull());
        PostPublisher broker = (id, seq, deadline) -> {
            int attempt = attempts.incrementAndGet();
            if (attempt == 1) {
                entered.countDown();
                release.join();
                return CompletableFuture.completedFuture(true);
            }
            if (attempt == 2) return oldConfirm;
            return CompletableFuture.completedFuture(true);
        };
        var relay = new PostDispatchService(posts, broker, throttle, config, Clock.systemUTC());
        try {
            var first = CompletableFuture.runAsync(relay::dispatchDue);
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            first.get(2, TimeUnit.SECONDS);
            assertThat(retryWritten.getCount()).isZero();
            relay.dispatchDue();
            verify(posts, times(2)).dispatched(eq(row), any(), isNotNull());
            relay.schedule();
            verify(posts, timeout(2000)).dispatched(eq(row), any(), isNull());
            release.complete(true);
            oldConfirm.complete(true);
        } finally {
            release.complete(true);
            relay.close();
        }
        verify(posts, times(3)).dispatched(eq(row), any(), any());
    }
}
