package com.fairdrop.fcfs.application;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.fcfs.domain.Sale;
import com.fairdrop.fcfs.domain.SaleRepository;

import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

class ActiveSalesTest {
    private final SaleRepository sales = mock(SaleRepository.class);
    private final DropQueryService drops = mock(DropQueryService.class);
    private final ActiveSales active = new ActiveSales(sales, drops, null, null);
    private final Sale oldSale = sale(1);
    private final Sale newSale = sale(2);
    private final CountDownLatch firstQuery = new CountDownLatch(1);
    private final CountDownLatch releaseFirst = new CountDownLatch(1);
    private final ExecutorService workers = Executors.newFixedThreadPool(2);

    private static Sale sale(long id) {
        return new Sale(id, id, null, null, 8, 20, "ACTIVE", null, null, null);
    }

    @BeforeEach
    void delayFirstSaleQuery() {
        var calls = new AtomicInteger();
        when(sales.active()).thenAnswer(invocation -> {
            if (calls.getAndIncrement() > 0) return List.of(newSale);
            firstQuery.countDown();
            releaseFirst.await();
            return List.of(oldSale);
        });
        when(drops.statusesInActiveSkin(anyCollection()))
                .thenReturn(Map.of(1L, DropStatus.DRAWN, 2L, DropStatus.DRAWN));
    }

    @AfterEach
    void stopWorkers() {
        releaseFirst.countDown();
        workers.shutdownNow();
    }

    @Test
    void firstOrderReadCanUseItsConnectionWhileRefreshWaitsForOne() throws Exception {
        var refresh = workers.submit(active::refresh);
        assertThat(firstQuery.await(5, SECONDS)).isTrue();
        assertThat(workers.submit(active::all).get(5, SECONDS)).containsExactly(newSale);
        releaseFirst.countDown();
        refresh.get(5, SECONDS);
        assertThat(active.all()).containsExactly(newSale);
    }

    @Test
    void lateColdReadCannotReplacePublishedRefresh() throws Exception {
        var read = workers.submit(active::all);
        assertThat(firstQuery.await(5, SECONDS)).isTrue();
        workers.submit(active::refresh).get(5, SECONDS);
        releaseFirst.countDown();
        read.get(5, SECONDS);
        assertThat(active.all()).containsExactly(newSale);
    }
}
