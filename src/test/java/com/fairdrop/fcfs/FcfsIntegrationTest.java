package com.fairdrop.fcfs;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.*;
import com.fairdrop.fcfs.application.*;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.*;
import com.fairdrop.support.IntegrationTestBase;

import org.junit.jupiter.api.*;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(
        properties = {
            "fairdrop.fcfs.listener.start-delay=24h",
            "fairdrop.fcfs.reserve-grace=1s",
            "fairdrop.fcfs.confirm-timeout=900ms",
            "fairdrop.fcfs.settle-after=2s"
        })
class FcfsIntegrationTest extends IntegrationTestBase {
    @Autowired SaleService sales;
    @Autowired ActiveSales active;
    @Autowired SaleRepository repo;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean Ledger ledger;
    @Autowired BackfillService backfill;
    @Autowired com.fairdrop.draw.DrawOutcomes draw;
    @Autowired Purchases purchases;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean StockStore stock;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean OrderMessages messages;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    @Autowired FcfsOrderWriter writer;
    @Autowired FcfsOrders payment;
    @Autowired ForfeitService forfeit;
    @Autowired JdbcClient db;
    @Autowired AdminDropService drops;
    @Autowired OrderIssuingService issuer;
    @Autowired Reconciliation reconcile;
    @Autowired SaleViews views;
    @Autowired OrderQueryService query;
    @Autowired TransactionTemplate tx;
    @Autowired RabbitListenerEndpointRegistry registry;
    @Autowired org.springframework.amqp.core.AmqpAdmin broker;

    @BeforeEach
    void clearPreviousTestDeliveries() {
        broker.purgeQueue("fairdrop.fcfs-order.test", false);
        broker.purgeQueue("fairdrop.fcfs-order.dlq.test", false);
    }

    static final AtomicLong users = new AtomicLong(500000);

    record Fixture(Sale sale, long sku) {}

    long[] drawn(int quota) {
        var now = LocalDateTime.now(Sale.OFFSET);
        var drop =
                drops.publish(
                        drops.createDraft(
                                        new DropForm(
                                                "库存核对",
                                                now.plusHours(1),
                                                now.plusHours(2),
                                                now.plusHours(3),
                                                30,
                                                List.of(new DropForm.SkuForm("白熊", quota, 59900))))
                                .id());
        db.sql(
                        """
INSERT INTO fd_draw(drop_id,status,entry_count,excluded_count,list_hash,exclusion_hash,config_hash,beacon,
 beacon_chain,beacon_genesis,beacon_period_s,beacon_round,late_commit,seed,frozen_at,committed_at)
VALUES (?,'PUBLISHED',0,0,'a','b','c','fixed','test',0,1,1,0,'a',NOW(3),NOW(3))
""")
                .param(drop.id())
                .update();
        db.sql("UPDATE fd_drop SET status='DRAWN' WHERE id=?").param(drop.id()).update();
        return new long[] {drop.id(), drop.skus().get(0).id()};
    }

    long create(long drop, long sku, int added) {
        Instant now = Instant.now();
        return sales.create(
                drop, 1, now.plusSeconds(180), now.plusSeconds(400), 2, 20, Map.of(sku, added));
    }

    Fixture open(int quota) {
        var d = drawn(quota);
        issuer.issueOnce();
        long id = create(d[0], d[1], 0);
        db.sql("UPDATE fd_fcfs_sale SET opens_at=NOW(3)-INTERVAL 1 SECOND WHERE id=?")
                .param(id)
                .update();
        var s = sales.require(id);
        active.warm(s);
        active.refresh();
        return new Fixture(s, d[1]);
    }

    Reservation reserve(Fixture f, long u) {
        var s = f.sale();
        return Reservation.decode(
                        s, u, s.bucket(u), stock.reserve(s, u, f.sku(), payment.newOrderNo()))
                .order();
    }

    String resv(Reservation r) {
        return "fcfs:{" + r.saleId() + ":" + r.stockBucket() + "}:resv";
    }

    String stockKey(Reservation r) {
        return resv(r).replace(":resv", ":stock");
    }

    void restore(Reservation r, String state) {
        redis.opsForHash()
                .put(
                        resv(r),
                        "" + r.userId(),
                        r.orderNo()
                                + "|"
                                + r.skuId()
                                + "|"
                                + state
                                + "|"
                                + (System.currentTimeMillis() - 301000));
    }

    long left(Fixture f) {
        return repo.buckets(f.sale.id()).stream()
                .mapToLong(b -> stock.remaining(f.sale.id(), b.stockBucket(), b.skuId()))
                .sum();
    }

    void awaitCompensation(Fixture f, Reservation order) {
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(4))
                .until(
                        () -> {
                            reconcile.run(f.sale);
                            return ledger.compensated(order.orderNo());
                        });
    }

    void settle(Fixture f) {
        db.sql("UPDATE fd_fcfs_sale SET cancelled_at=NOW(3)-INTERVAL 3 MINUTE WHERE id=?")
                .param(f.sale.id())
                .update();
        reconcile.settle(sales.require(f.sale.id()));
    }

    @Test
    void gateAndCompressedReleaseRemainExactAboveSignedInt() {
        var d = drawn(Integer.MAX_VALUE);
        assertThatThrownBy(() -> create(d[0], d[1], 10))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("BACKFILL_NOT_FINISHED"));
        issuer.issueOnce();
        long id = create(d[0], d[1], 1000000);
        long quantity = (long) Integer.MAX_VALUE + 1000000;
        assertThat(repo.skus(id).get(0).quantity()).isEqualTo(quantity);
        assertThat(repo.buckets(id).stream().mapToLong(SaleRepository.Bucket::initialStock).sum())
                .isEqualTo(quantity);
        assertThatThrownBy(() -> create(d[0], d[1], 0))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("SALE_ALREADY_ACTIVE"));
    }

    @Test
    void duplicateRollbackAndReturnKeepTheDatabaseLimit() {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        writer.handle(r);
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isOne();
        tx.executeWithoutResult(
                t -> {
                    forfeit.forfeit(r.userId(), r.orderNo());
                    t.setRollbackOnly();
                });
        assertThat(ledger.returns()).noneMatch(x -> x.order().orderNo().equals(r.orderNo()));
        forfeit.forfeit(r.userId(), r.orderNo());
        writer.returnOnce();
        writer.returnOnce();
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isZero();
        assertThat(left(f)).isEqualTo(8);
        writer.handle(r);
        assertThatThrownBy(() -> purchases.buy(r.dropId(), r.userId(), r.skuId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.properties()).containsEntry("orderNo", r.orderNo()));
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("SETTLED");
        assertThat(repo.skus(create(r.dropId(), r.skuId(), 2)).get(0).quantity()).isEqualTo(10);
    }

    @Test
    void lostClaimAndConfirmationAreDistinguishedByCommittedOrder() {
        var f = open(12);
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        restore(r, "R");
        reconcile.run(f.sale);
        assertThat(stock.transition(r, "reclaim", 0)).isEqualTo("P");
        assertThat(ledger.compensated(r.orderNo())).isFalse();
        var orphan = reserve(f, users.incrementAndGet());
        restore(orphan, "C");
        reconcile.run(f.sale);
        assertThat(ledger.compensated(orphan.orderNo())).isFalse();
        restore(orphan, "R");
        awaitCompensation(f, orphan);
        var replacement = reserve(f, orphan.userId());
        writer.handle(orphan);
        writer.handle(replacement);
        assertThat(ledger.rejection(orphan.orderNo())).isNull();
        assertThat(views.me(r.dropId(), orphan.userId()).get("compensated")).isEqualTo(List.of());
        assertThat(left(f)).isEqualTo(10);
    }

    @Test
    void missingReservationAndLostDedupeGetDurableRejections() {
        var f = open(12);
        var lost = reserve(f, users.incrementAndGet());
        redis.opsForHash().delete(resv(lost), "" + lost.userId());
        writer.handle(lost);
        writer.handle(lost);
        assertThat(ledger.rejection(lost.orderNo())).isEqualTo("RESERVATION_LOST");
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        redis.opsForValue().setBit(resv(r).replace(":resv", ":dedupe"), r.userId(), false);
        var duplicate = reserve(f, r.userId());
        long before = left(f);
        writer.handle(duplicate);
        assertThat(ledger.rejection(duplicate.orderNo())).isEqualTo("HAS_ORDER");
        assertThat(left(f)).isEqualTo(before + 1);
    }

    @Test
    void extraRedisStockCannotCreateAnExtraPaymentOrder() {
        var f = open(1);
        long even = 2 * users.incrementAndGet();
        var r = reserve(f, even);
        writer.handle(r);
        redis.opsForHash().delete(resv(r), "" + even);
        redis.opsForHash().increment(stockKey(r), "" + f.sku(), 1);
        var extra = reserve(f, even + 2);
        writer.handle(extra);
        writer.handle(extra);
        assertThat(ledger.rejection(extra.orderNo())).isEqualTo("OVERSOLD");
        assertThat(payment.orderOf(even + 2, r.dropId())).isEmpty();
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isOne();
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        settle(f);
        assertThat(ledger.audits(f.sale.id())).anyMatch(a -> "ORDER_DIFF".equals(a.reason()));
    }

    @Test
    void realPublisherIsVisibleBeforeAndAfterConsumer() throws Exception {
        var f = open(6);
        long u = users.incrementAndGet();
        var result = purchases.buy(f.sale.dropId(), u, f.sku()).get(5, TimeUnit.SECONDS);
        assertThat(result.result()).isEqualTo("PURCHASED");
        assertThat(query.myPage(u, f.sale.dropId(), 1, 1).pending())
                .singleElement()
                .satisfies(p -> assertThat(p.order().orderNo()).isEqualTo(result.orderNo()));
        var listener = registry.getListenerContainer("fcfs-orders");
        listener.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .until(() -> ledger.purchased(result.orderNo()));
        } finally {
            listener.stop();
        }
        assertThat(query.myPage(u, f.sale.dropId(), 2, 1).pending()).isEmpty();
        assertThat(payment.orderOf(u, f.sale.dropId()).orElseThrow().orderNo())
                .isEqualTo(result.orderNo());
    }

    @Test
    void publicAndAdminScopeAndNotReadyRetryAfter() throws Exception {
        var f = open(4);
        String token = login("139" + String.format("%08d", users.incrementAndGet()));
        mvc.perform(get("/api/drops/" + f.sale.dropId() + "/fcfs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sale.phase").value("OPEN"));
        mvc.perform(bearer(get("/api/admin/fcfs-sales/" + f.sale.id()), token))
                .andExpect(status().isForbidden());
        for (int i = 0; i < 2; i++)
            redis.opsForHash().delete("fcfs:{" + f.sale.id() + ":" + i + "}:win", "ready");
        mvc.perform(
                        bearer(post("/api/drops/" + f.sale.dropId() + "/fcfs/purchases"), token)
                                .contentType("application/json")
                                .content("{\"skuId\":" + f.sku() + "}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"));
    }

    @Test
    void skewedConcurrentBuyersConsumeEveryUnitExactlyOnce() throws Exception {
        var f = open(100);
        var latch = new CountDownLatch(1);
        var accepted = ConcurrentHashMap.<String>newKeySet();
        var pool = Executors.newFixedThreadPool(32);
        try {
            var jobs = new ArrayList<Future<?>>();
            for (int i = 0; i < 1000; i++) {
                long user = 2 * users.incrementAndGet();
                jobs.add(
                        pool.submit(
                                () -> {
                                    latch.await();
                                    try {
                                        var result =
                                                purchases
                                                        .buy(f.sale.dropId(), user, f.sku)
                                                        .get(10, TimeUnit.SECONDS);
                                        if ("PURCHASED".equals(result.result()))
                                            accepted.add(result.orderNo());
                                    } catch (BizException failure) {
                                        assertThat(failure.code()).isIn("SOLD_OUT", "SERVICE_BUSY");
                                    }
                                    return null;
                                }));
            }
            latch.countDown();
            for (var job : jobs) job.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        var listener = registry.getListenerContainer("fcfs-orders");
        listener.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(30))
                    .until(() -> repo.skus(f.sale.id()).get(0).sold() == 100);
        } finally {
            listener.stop();
        }
        var facts = ledger.facts(f.sale.id());
        assertThat(facts).hasSize(100);
        assertThat(facts).extracting(Ledger.OrderFact::userId).doesNotHaveDuplicates();
        assertThat(facts).extracting(Ledger.OrderFact::orderNo).containsAll(accepted);
        assertThat(accepted).isNotEmpty();
        assertThat(left(f)).isZero();
        assertThat(repo.transfers(f.sale.id(), "DONE")).isPositive();
    }

    @Test
    void sameUserRetriesReuseOneReservationAcrossConcurrentRequests() throws Exception {
        var f = open(20);
        long u = users.incrementAndGet();
        var gate = new CountDownLatch(1);
        var nos = new HashSet<String>();
        var pool = Executors.newFixedThreadPool(12);
        try {
            var jobs = new ArrayList<Future<String>>();
            for (int i = 0; i < 50; i++)
                jobs.add(
                        pool.submit(
                                () -> {
                                    gate.await();
                                    return purchases.buy(f.sale.dropId(), u, f.sku).get().orderNo();
                                }));
            gate.countDown();
            for (var job : jobs) nos.add(job.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertThat(nos).hasSize(1);
        assertThat(left(f)).isEqualTo(19);
        assertThat(purchases.buy(f.sale.dropId(), u, -1).get().skuId()).isEqualTo(f.sku);
        var entry = stock.pending(List.of(f.sale), u).get(0);
        writer.handle(entry);
        writer.handle(entry);
        assertThat(ledger.facts(f.sale.id())).hasSize(1);
    }

    @Test
    void stalledTransferResumesAfterDebitOnlyAndCannotMoveTwice() {
        var f = open(20);
        var t =
                new StockStore.Transfer(
                        "resume-" + f.sale.id(), f.sale.id(), f.sku, "pool", "0", 50);
        repo.start(t);
        long n = stock.take(t);
        assertThat(n).isEqualTo(4);
        assertThat(left(f)).isEqualTo(16);
        db.sql(
                        "UPDATE fd_stock_transfer SET created_at=NOW(3)-INTERVAL 20 SECOND WHERE"
                                + " transfer_no=?")
                .param(t.transferNo())
                .update();
        reconcile.run(f.sale);
        reconcile.run(f.sale);
        assertThat(stock.take(t)).isEqualTo(4);
        stock.give(t, n);
        assertThat(left(f)).isEqualTo(20);
        assertThat(repo.transfers(f.sale.id(), "DONE")).isOne();
    }

    @Test
    void settledReturnSkipsOldStockAndNewSaleIncludesClosedOrder() {
        var f = open(5);
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("SETTLED");
        forfeit.forfeit(r.userId(), r.orderNo());
        writer.returnOnce();
        assertThat(ledger.facts(f.sale.id()).get(0).returnState()).isEqualTo("SKIPPED");
        assertThat(left(f)).isEqualTo(4);
        assertThat(repo.skus(create(r.dropId(), f.sku, 0)).get(0).quantity()).isEqualTo(5);
    }

    @Test
    void missingPersistenceBlocksSettlementUntilRejectedReceiptCleaned() {
        var f = open(10);
        var r = reserve(f, users.incrementAndGet());
        restore(r, "P");
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        assertThat(ledger.audits(f.sale.id())).anyMatch(a -> "PERSIST_MISSING".equals(a.reason()));
        ledger.reject(r, "HAS_ORDER");
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("SETTLED");
        assertThat(left(f)).isEqualTo(10);
    }

    @Test
    void newSaleRejectsConcurrentAdminOrInvalidInput() throws Exception {
        var d = drawn(3);
        issuer.issueOnce();
        assertThatThrownBy(
                        () ->
                                sales.create(
                                        d[0],
                                        1,
                                        Instant.now(),
                                        Instant.now().plusSeconds(10),
                                        8,
                                        20,
                                        Map.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("INVALID_REQUEST"));
        var gate = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<String> create =
                    () -> {
                        gate.await();
                        try {
                            create(d[0], d[1], 1);
                            return "CREATED";
                        } catch (BizException e) {
                            return e.code();
                        }
                    };
            var a = pool.submit(create);
            var b = pool.submit(create);
            gate.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CREATED", "SALE_ALREADY_ACTIVE");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void timedOutReservationCanResumeUsingOriginalSkuAndNumber() {
        var f = open(8);
        long u = users.incrementAndGet();
        org.mockito.Mockito.doAnswer(
                        call -> {
                            call.callRealMethod();
                            throw new io.lettuce.core.RedisCommandTimeoutException("test");
                        })
                .doCallRealMethod()
                .when(stock)
                .reserve(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq(u),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString());
        assertThatThrownBy(() -> purchases.buy(f.sale.dropId(), u, f.sku))
                .isInstanceOf(io.lettuce.core.RedisCommandTimeoutException.class);
        var original = stock.pending(List.of(f.sale), u).get(0);
        var result = purchases.buy(f.sale.dropId(), u, f.sku).join();
        assertThat(result.orderNo()).isEqualTo(original.orderNo());
        assertThat(left(f)).isEqualTo(7);
    }

    @Test
    void unknownBrokerConfirmCompensatesBeforeLateDelivery() {
        var f = open(8);
        long u = users.incrementAndGet();
        org.mockito.Mockito.doReturn(CompletableFuture.completedFuture(false))
                .when(messages)
                .publish(org.mockito.ArgumentMatchers.any());
        var result = purchases.buy(f.sale.dropId(), u, f.sku).join();
        assertThat(result.result()).isEqualTo("PROCESSING");
        var order = stock.pending(List.of(f.sale), u).get(0);
        restore(order, "R");
        awaitCompensation(f, order);
        writer.handle(order);
        assertThat(ledger.compensated(order.orderNo())).isTrue();
        assertThat(ledger.rejection(order.orderNo())).isNull();
        assertThat(left(f)).isEqualTo(8);
    }

    @Test
    void redisReadOnlyRequeuesRealMessageThenRecoveryBuildsOrder() throws Exception {
        var f = open(8);
        var order = reserve(f, users.incrementAndGet());
        var fault =
                new io.lettuce.core.RedisCommandExecutionException(
                        "ERR Error running script READONLY You can't write against a read only"
                                + " replica.");
        org.mockito.Mockito.doThrow(fault, fault, fault, fault)
                .doCallRealMethod()
                .when(stock)
                .transition(order, "claim", 0);
        double before = meters.counter("fcfs.order.redis_requeued").count();
        int dead = messages.deadLetters();
        var container = registry.getListenerContainer("fcfs-orders");
        assertThat(messages.publish(order).get(5, TimeUnit.SECONDS)).isTrue();
        container.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(15))
                    .until(() -> ledger.purchased(order.orderNo()));
        } finally {
            container.stop();
        }
        assertThat(meters.counter("fcfs.order.redis_requeued").count()).isGreaterThan(before);
        assertThat(messages.deadLetters()).isEqualTo(dead);
    }

    @Test
    void luaProgrammingFaultIsDeadLettered() {
        var f = open(8);
        var order = reserve(f, users.incrementAndGet());
        org.mockito.Mockito.doThrow(
                        new io.lettuce.core.RedisCommandExecutionException(
                                "ERR user_script:1: invalid action"))
                .when(stock)
                .transition(order, "claim", 0);
        int before = messages.deadLetters();
        var container = registry.getListenerContainer("fcfs-orders");
        assertThat(messages.publish(order).join()).isTrue();
        container.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .until(() -> messages.deadLetters() > before);
        } finally {
            container.stop();
        }
        assertThat(ledger.purchased(order.orderNo())).isFalse();
    }

    @Test
    void countedReturnRemainsReplayableAfterRedisFailure() {
        var f = open(8);
        var order = reserve(f, users.incrementAndGet());
        writer.handle(order);
        forfeit.forfeit(order.userId(), order.orderNo());
        org.mockito.Mockito.doThrow(new io.lettuce.core.RedisCommandTimeoutException("test"))
                .doCallRealMethod()
                .when(stock)
                .transition(order, "return", 0);
        assertThatThrownBy(writer::returnOnce)
                .isInstanceOf(io.lettuce.core.RedisCommandTimeoutException.class);
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isZero();
        assertThat(left(f)).isEqualTo(7);
        assertThat(ledger.facts(f.sale.id()).get(0).returnState()).isEqualTo("COUNTED");
        writer.returnOnce();
        assertThat(left(f)).isEqualTo(8);
    }

    @Test
    void releaseRangeInclusiveBoundariesAndWinnerDedupe() {
        var d = drawn(4);
        long winner = users.incrementAndGet();
        String bucket = "sku:" + d[1];
        db.sql(
                        "INSERT INTO"
                            + " fd_draw_result(drop_id,user_id,bucket_key,bucket_rank,won,score,entry_ref)"
                            + " VALUES(?,?,?,1,1,'0',?)")
                .params(d[0], winner, bucket, String.format("%016x", winner))
                .update();
        issuer.issueOnce();
        for (int slot : new int[] {1, 2, 3, 4, 5})
            assertThat(
                            backfill.handled(
                                    new com.fairdrop.payment.domain.BackfillEvent(
                                            d[0], bucket, slot, 2)))
                    .isEqualTo(slot >= 2 && slot <= 4);
        var s = sales.require(create(d[0], d[1], 0));
        assertThat(repo.skus(s.id()).get(0).quantity()).isEqualTo(3);
        db.sql("UPDATE fd_fcfs_sale SET opens_at=NOW(3)-INTERVAL 1 SECOND WHERE id=?")
                .param(s.id())
                .update();
        s = sales.require(s.id());
        active.warm(s);
        active.refresh();
        assertThatThrownBy(() -> purchases.buy(d[0], winner, d[1]))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("ALREADY_HAS_ORDER"));
    }

    @Test
    void v1PriceIsRejectedWithoutAllocatingStock() {
        var d = drawn(5);
        String snapshot =
                draw.pinnedSnapshot(d[0])
                        .canonicalJson()
                        .replace("\"schemaVersion\":2", "\"schemaVersion\":1")
                        .replaceAll("\"priceCents\":[0-9]+,", "");
        db.sql("UPDATE fd_drop SET config_snapshot=?, config_hash=SHA2(?,256) WHERE id=?")
                .params(snapshot, snapshot, d[0])
                .update();
        assertThatThrownBy(() -> create(d[0], d[1], 0))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("DROP_HAS_NO_PRICE"));
        assertThat(repo.history(d[0])).isEmpty();
    }

    @Test
    void repeatedWarmAndCancellationRepairKeepAlreadyAcceptedOrder() {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        active.warm(f.sale);
        assertThat(left(f)).isEqualTo(7);
        org.mockito.Mockito.doThrow(new io.lettuce.core.RedisCommandTimeoutException("test"))
                .doCallRealMethod()
                .when(stock)
                .cancel(org.mockito.ArgumentMatchers.any());
        views.cancel(f.sale.id());
        var cancelled = sales.require(f.sale.id());
        assertThat(cancelled.cancelledAt()).isNotNull();
        reconcile.run(cancelled);
        assertThatThrownBy(() -> purchases.buy(f.sale.dropId(), users.incrementAndGet(), f.sku))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("SALE_CANCELLED"));
        writer.handle(r);
        assertThat(ledger.purchased(r.orderNo())).isTrue();
    }

    @Test
    void lostReturnPassesRedisConservationButLeavesOrderDiff() {
        var f = open(8);
        var order = reserve(f, users.incrementAndGet());
        writer.handle(order);
        forfeit.forfeit(order.userId(), order.orderNo());
        writer.returnOnce();
        restore(order, "P");
        redis.opsForHash().increment(stockKey(order), "" + f.sku, -1);
        settle(f);
        settle(f);
        assertThat(ledger.audits(f.sale.id()))
                .anyMatch(a -> "ORDER_DIFF".equals(a.reason()))
                .noneMatch(a -> "STOCK_DIFF".equals(a.reason()));
        assertThat(repo.skus(create(order.dropId(), f.sku, 0)).get(0).quantity()).isEqualTo(8);
    }

    @Test
    void lostCompensationReplaysSameReceiptAndRestoresConservation() {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        restore(r, "R");
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(4))
                .until(
                        () -> {
                            reconcile.run(f.sale);
                            return ledger.compensated(r.orderNo());
                        });
        restore(r, "R");
        redis.opsForHash().increment(stockKey(r), "" + f.sku, -1);
        redis.opsForValue().setBit(resv(r).replace(":resv", ":dedupe"), r.userId(), true);
        reconcile.run(f.sale);
        assertThat(left(f)).isEqualTo(8);
        assertThat(ledger.failures(r.userId(), r.dropId(), false)).hasSize(1);
    }

    @Test
    void consumerWinsBetweenScanAndCompensationWithoutFalseManual() {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        restore(r, "R");
        org.mockito.Mockito.doAnswer(
                        call -> {
                            writer.handle(r);
                            return call.callRealMethod();
                        })
                .when(ledger)
                .purchased(r.orderNo());
        reconcile.run(f.sale);
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isOne();
        assertThat(ledger.audits(f.sale.id())).isEmpty();
    }

    @Test
    void lostRedisPendingReadLeavesPaymentPageAvailable() {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        org.mockito.Mockito.doThrow(new io.lettuce.core.RedisCommandTimeoutException("test"))
                .when(stock)
                .pending(
                        org.mockito.ArgumentMatchers.anyCollection(),
                        org.mockito.ArgumentMatchers.eq(r.userId()));
        var page = query.myPage(r.userId(), r.dropId(), 1, 1);
        assertThat(page.pending()).isEmpty();
        assertThat(page.page().items())
                .extracting(OrderSummary::orderNo)
                .containsExactly(r.orderNo());
    }

    @Test
    void preconfirmedReservationSurvivesGraceAndConsumerRestart() throws Exception {
        var f = open(4);
        long u = users.incrementAndGet();
        var result = purchases.buy(f.sale.dropId(), u, f.sku).get(5, TimeUnit.SECONDS);
        var order = stock.pending(List.of(f.sale), u).get(0);
        assertThat(result.result()).isEqualTo("PURCHASED");
        restore(order, "C");
        reconcile.run(f.sale);
        assertThat(ledger.compensated(result.orderNo())).isFalse();
        var container = registry.getListenerContainer("fcfs-orders");
        container.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .until(() -> ledger.purchased(result.orderNo()));
        } finally {
            container.stop();
        }
        assertThat(left(f)).isEqualTo(3);
    }

    @Test
    void compensationReceiptCommitsBeforeRedisAndLateDelivery() {
        var f = open(4);
        var r = reserve(f, users.incrementAndGet());
        restore(r, "R");
        org.mockito.Mockito.doAnswer(
                        call -> {
                            assertThat(ledger.compensated(r.orderNo())).isTrue();
                            var result = call.callRealMethod();
                            writer.handle(r);
                            throw new io.lettuce.core.RedisCommandTimeoutException("reply lost");
                        })
                .when(stock)
                .transition(
                        org.mockito.ArgumentMatchers.argThat(x -> x.orderNo().equals(r.orderNo())),
                        org.mockito.ArgumentMatchers.eq("compensate"),
                        org.mockito.ArgumentMatchers.anyLong());
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(4))
                .untilAsserted(
                        () ->
                                assertThatThrownBy(() -> reconcile.run(f.sale))
                                        .isInstanceOf(
                                                io.lettuce.core.RedisCommandTimeoutException
                                                        .class));
        assertThat(ledger.compensated(r.orderNo())).isTrue();
        assertThat(ledger.rejection(r.orderNo())).isNull();
        assertThat(left(f)).isEqualTo(4);
        assertThat((List<?>) views.me(r.dropId(), r.userId()).get("compensated")).hasSize(1);
    }

    @Test
    void soldOutMarkerPreventsEmptyTransfersAndExpiresAfterOtherBucketReturns() {
        var f = open(2);
        long u = 2 * users.incrementAndGet();
        var first = reserve(f, u);
        writer.handle(first);
        var second = reserve(f, u + 1);
        writer.handle(second);
        assertThatThrownBy(() -> purchases.buy(f.sale.dropId(), u + 2, f.sku))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("SOLD_OUT"));
        assertThat(repo.transfers(f.sale.id(), "DONE")).isZero();
        org.mockito.Mockito.clearInvocations(stock);
        assertThatThrownBy(() -> purchases.buy(f.sale.dropId(), u + 4, f.sku))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("SOLD_OUT"));
        org.mockito.Mockito.verify(stock, org.mockito.Mockito.never())
                .lock(
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString());
        forfeit.forfeit(second.userId(), second.orderNo());
        writer.returnOnce();
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(4))
                .until(() -> !stock.soldOut(f.sale.id(), f.sku));
        var next = purchases.buy(f.sale.dropId(), u + 4, f.sku).join();
        assertThat(next.result()).isEqualTo("PURCHASED");
        assertThat(left(f)).isZero();
        assertThat(repo.transfers(f.sale.id(), "DONE")).isOne();
    }

    @Test
    void recentReservationAndUnfinishedTransferBlockSettlementButUnrelatedQueueDoesNot() {
        var f = open(8);
        var pending = reserve(f, users.incrementAndGet());
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        writer.handle(pending);
        var transfer =
                new StockStore.Transfer(
                        "recent-" + f.sale.id(), f.sale.id(), f.sku, "pool", "0", 1);
        repo.start(transfer);
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        long taken = stock.take(transfer);
        stock.give(transfer, taken);
        repo.done(transfer.transferNo(), taken);
        var other = open(4);
        messages.publish(reserve(other, users.incrementAndGet())).join();
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("SETTLED");
    }

    @Test
    void closedReservationBlocksSettlementUntilReturnCompletes() {
        var f = open(6);
        var r = reserve(f, users.incrementAndGet());
        writer.handle(r);
        forfeit.forfeit(r.userId(), r.orderNo());
        // 模拟结算刚读完快照时恰好提交了关单，在最终 UPDATE 仍能挡住。
        assertThat(repo.settle(f.sale.id())).isFalse();
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isOne();
        org.mockito.Mockito.doThrow(new io.lettuce.core.RedisCommandTimeoutException("test"))
                .doCallRealMethod()
                .when(stock)
                .transition(r, "return", 0);
        assertThatThrownBy(writer::returnOnce)
                .isInstanceOf(io.lettuce.core.RedisCommandTimeoutException.class);
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("ACTIVE");
        writer.returnOnce();
        settle(f);
        assertThat(sales.require(f.sale.id()).status()).isEqualTo("SETTLED");
    }

    @Test
    void signedInBuyerGetsRetryAfterWhenReservationReplyTimesOut() throws Exception {
        var f = open(6);
        String token = login("139" + String.format("%08d", users.incrementAndGet()));
        org.mockito.Mockito.doThrow(new io.lettuce.core.RedisCommandTimeoutException("test"))
                .when(stock)
                .reserve(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString());
        mvc.perform(
                        bearer(post("/api/drops/" + f.sale.dropId() + "/fcfs/purchases"), token)
                                .contentType("application/json")
                                .content("{\"skuId\":" + f.sku + "}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("SERVICE_BUSY"));
    }

    @Test
    void allSlotsAlreadyWonRequireExplicitRestock() {
        var d = drawn(1);
        long user = users.incrementAndGet();
        db.sql(
                        "INSERT INTO"
                            + " fd_draw_result(drop_id,user_id,bucket_key,bucket_rank,won,score,entry_ref)"
                            + " VALUES(?,?,?,1,1,'0',?)")
                .params(d[0], user, "sku:" + d[1], String.format("%016x", user))
                .update();
        issuer.issueOnce();
        assertThatThrownBy(() -> create(d[0], d[1], 0))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("NOTHING_TO_SELL"));
        assertThat(repo.skus(create(d[0], d[1], 2)).get(0).quantity()).isEqualTo(2);
    }

    @Test
    void interruptedWarmRetriesOnlyTheUnpreparedBucket() {
        var d = drawn(10);
        issuer.issueOnce();
        long id = create(d[0], d[1], 0);
        db.sql("UPDATE fd_fcfs_sale SET opens_at=NOW(3)-INTERVAL 1 SECOND WHERE id=?")
                .param(id)
                .update();
        var s = sales.require(id);
        org.mockito.Mockito.doThrow(
                        new io.lettuce.core.RedisCommandTimeoutException("warm interrupted"))
                .doCallRealMethod()
                .when(stock)
                .warm(
                        org.mockito.ArgumentMatchers.eq(s),
                        org.mockito.ArgumentMatchers.eq("1"),
                        org.mockito.ArgumentMatchers.anyMap(),
                        org.mockito.ArgumentMatchers.anyList());
        assertThatThrownBy(() -> active.warm(s))
                .isInstanceOf(io.lettuce.core.RedisCommandTimeoutException.class);
        assertThat(sales.require(id).warmedAt()).isNull();
        var f = new Fixture(s, d[1]);
        long even = 2 * users.incrementAndGet();
        var r = reserve(f, even);
        assertThat(stock.reserve(s, even + 1, f.sku, payment.newOrderNo()))
                .isEqualTo("SALE_NOT_READY");
        active.warm(s);
        assertThat(sales.require(id).warmedAt()).isNotNull();
        assertThat(left(f)).isEqualTo(9);
        writer.handle(r);
        assertThat(repo.skus(id).get(0).sold()).isOne();
    }

    @Test
    void temporaryDatabaseFailureRollsBackPaymentAndRetriesTheMessage() throws Exception {
        var f = open(8);
        var r = reserve(f, users.incrementAndGet());
        org.mockito.Mockito.doThrow(
                        new org.springframework.jdbc.CannotGetJdbcConnectionException("test"),
                        new org.springframework.dao.TransientDataAccessResourceException("test"))
                .doCallRealMethod()
                .when(ledger)
                .increment(r);
        var container = registry.getListenerContainer("fcfs-orders");
        assertThat(messages.publish(r).get(5, TimeUnit.SECONDS)).isTrue();
        container.start();
        try {
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .until(() -> ledger.purchased(r.orderNo()));
        } finally {
            container.stop();
        }
        assertThat(payment.orderOf(r.userId(), r.dropId()).orElseThrow().orderNo())
                .isEqualTo(r.orderNo());
        assertThat(ledger.facts(f.sale.id())).hasSize(1);
        assertThat(repo.skus(f.sale.id()).get(0).sold()).isOne();
        assertThat(messages.deadLetters()).isZero();
    }

    @Test
    void rolledBackTransferSequenceCannotReplayAnEarlierDebit() {
        var f = open(10);
        long u = 2 * users.incrementAndGet();
        for (int i = 0; i < 4; i++) reserve(f, u + 2 * i);
        String prefix = f.sale.id() + ":" + f.sku + ":0:";
        var old = new StockStore.Transfer(prefix + "1", f.sale.id(), f.sku, "pool", "0", 50);
        assertThat(repo.start(old)).isTrue();
        repo.done(old.transferNo(), 0);
        redis.opsForValue().set("fcfs:{" + f.sale.id() + ":0}:xseq", "0");
        assertThat(purchases.buy(f.sale.dropId(), u + 20, f.sku).join().result())
                .isEqualTo("PURCHASED");
        assertThat(repo.lastSequence(f.sale.id(), "0")).isEqualTo(2);
        assertThat(left(f)).isEqualTo(5);
        assertThat(repo.transfers(f.sale.id(), "DONE")).isEqualTo(2);
    }
}
