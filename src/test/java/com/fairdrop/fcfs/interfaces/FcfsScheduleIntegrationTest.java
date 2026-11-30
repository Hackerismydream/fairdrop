package com.fairdrop.fcfs.interfaces;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import com.fairdrop.draw.DrawRunner;
import com.fairdrop.fcfs.application.ActiveSales;
import com.fairdrop.support.IntegrationTestBase;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@DirtiesContext
@TestPropertySource(
        properties = {"fairdrop.fcfs.schedules.enabled=true", "fairdrop.draw.scheduled=true"})
class FcfsScheduleIntegrationTest extends IntegrationTestBase {
    @Autowired ApplicationContext context;
    @Autowired FcfsSchedules schedules;
    @MockitoSpyBean ActiveSales sales;
    @MockitoSpyBean DrawRunner draw;

    @Test
    void duplicateRefreshIsSkippedWhileDrawKeepsItsOwnScheduler() throws Exception {
        assertThat(context.getBeansOfType(TaskScheduler.class)).containsOnlyKeys("taskScheduler");
        var release = new CountDownLatch(1);
        var started = new CompletableFuture<String>();
        var drawThread = new CompletableFuture<String>();
        var entries = new AtomicInteger();
        doAnswer(
                        call -> {
                            drawThread.complete(Thread.currentThread().getName());
                            return null;
                        })
                .when(draw)
                .tick();
        doAnswer(
                        call -> {
                            entries.incrementAndGet();
                            started.complete(Thread.currentThread().getName());
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new IllegalStateException("等待重复触发超时");
                            return null;
                        })
                .when(sales)
                .refresh();
        try {
            assertThat(started.get(5, TimeUnit.SECONDS)).startsWith("fcfs-");
            schedules.refresh();
            assertThat(drawThread.get(5, TimeUnit.SECONDS)).startsWith("scheduling-");
            assertThat(entries.get()).isOne();
        } finally {
            release.countDown();
        }
    }
}
