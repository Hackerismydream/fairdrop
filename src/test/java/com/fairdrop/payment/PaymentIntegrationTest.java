package com.fairdrop.payment;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.*;
import com.fairdrop.payment.infrastructure.mock.*;
import com.fairdrop.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PaymentIntegrationTest extends IntegrationTestBase {
    @Autowired JdbcClient db;
    @Autowired TransactionTemplate tx;
    @Autowired AdminDropService drops;
    @Autowired DrawOutcomes draw;
    @Autowired MyDrawQuery drawQuery;
    @Autowired OrderIssuingService issuer;
    @MockitoSpyBean OrderRepository orders;
    @Autowired BackfillRepository backfill;
    @Autowired BackfillService consumer;
    @Autowired OutboxRelayService relay;
    @Autowired OrderClosingService closing;
    @Autowired PaymentService payments;
    @Autowired PaymentRecoveryService recovery;
    @Autowired FcfsOrders fcfs;
    @Autowired WaitlistLookup waitlist;
    @Autowired MockPaymentChannel channel;
    @Autowired MockSignature signer;
    @Autowired ObjectMapper json;
    @MockitoSpyBean PaymentFaults faults;
    private static final AtomicLong USERS = new AtomicLong(1_000_000);

    @BeforeEach
    void resetIndependentWork() {
        update("DELETE FROM fd_outbox");
        update("DELETE FROM fd_refund");
        channel.reset();
    }

    record Fixture(long drop, long sku, String bucket, List<Long> users) {}

    Fixture fixture(int quota, int size, int cents) {
        return fixture(quota, size, cents, 2);
    }

    Fixture fixture(int quota, int size, int cents, int emptyQuota) {
        var now = LocalDateTime.now(OrderSummary.OFFSET);
        var d =
                drops.publish(
                        drops.createDraft(
                                        new DropForm(
                                                "支付测试",
                                                now.plusHours(1),
                                                now.plusHours(2),
                                                now.plusHours(3),
                                                4,
                                                List.of(
                                                        new DropForm.SkuForm("甲", quota, cents),
                                                        new DropForm.SkuForm("空桶", emptyQuota, 0))))
                                .id());
        long sku = d.skus().get(0).id();
        String bucket = DrawOutcomes.bucketKey(sku);
        db.sql(
                        """
INSERT INTO fd_draw(drop_id,status,entry_count,excluded_count,list_hash,exclusion_hash,config_hash,beacon,
 beacon_chain,beacon_genesis,beacon_period_s,beacon_round,late_commit,seed,frozen_at,committed_at)
VALUES (?,'PUBLISHED',?,0,'a','b','c','fixed','test',0,1,1,0,'a',NOW(3),NOW(3))
""")
                .params(d.id(), size)
                .update();
        List<Long> ids = new ArrayList<>();
        for (int rank = 1; rank <= size; rank++) {
            long u = USERS.incrementAndGet();
            ids.add(u);
            db.sql(
                            """
INSERT INTO fd_draw_result(drop_id,user_id,bucket_key,bucket_rank,won,score,entry_ref) VALUES (?,?,?,?,?,'0',?)
""")
                    .params(d.id(), u, bucket, rank, rank <= quota, String.format("%016x", u))
                    .update();
        }
        return new Fixture(d.id(), sku, bucket, ids);
    }

    Order order(Fixture f, int rank) {
        return orders.byUser(f.drop(), f.users().get(rank - 1), false).orElseThrow();
    }

    int number(String sql, Object... args) {
        return db.sql(sql).params(args).query(Integer.class).single();
    }

    void update(String sql, Object... args) {
        db.sql(sql).params(args).update();
    }

    PaymentChannel.Receipt paid(String no, int cents) {
        return new PaymentChannel.Receipt(no, "T" + no, cents, Instant.now());
    }

    static void together(Runnable a, Runnable b) throws Exception {
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(2);
        var first =
                CompletableFuture.runAsync(
                        () -> {
                            ready.countDown();
                            await(start);
                            a.run();
                        });
        var second =
                CompletableFuture.runAsync(
                        () -> {
                            ready.countDown();
                            await(start);
                            b.run();
                        });
        try {
            await(ready);
        } finally {
            start.countDown();
        }
        CompletableFuture.allOf(first, second).get(15, TimeUnit.SECONDS);
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("协调线程超时");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void issuerPinsPriceClaimsOnceAndReleasesEmptySlots() throws Exception {
        var f = fixture(5, 3, 230);
        update("UPDATE fd_drop_sku SET price_cents=999 WHERE id=?", f.sku());
        together(issuer::issueOnce, issuer::issueOnce);
        issuer.issueOnce();
        assertThat(order(f, 1).amountCents()).isEqualTo(230);
        assertThat(number("SELECT COUNT(*) FROM fd_order WHERE drop_id=?", f.drop())).isEqualTo(3);
        assertThat(
                        number(
                                "SELECT SUM(slot_count) FROM fd_slot_release WHERE drop_id=? AND"
                                        + " last_round IS NULL",
                                f.drop()))
                .isEqualTo(4);
        assertThat(backfill.cursors(f.drop()))
                .allMatch(c -> c.nextRank() == c.quota() + 1 && c.exhaustedAt() != null);
        assertThat(fcfs.backfillFinished(f.drop())).isTrue();
        var free = fixture(1, 1, 0);
        issuer.issueOnce();
        assertThat(order(free, 1).status()).isEqualTo(OrderStatus.PAID);
        assertThat(order(free, 1).paidAt()).isBefore(order(free, 1).expireAt());
        assertThat(backfill.releaseCount(free.drop(), free.bucket())).isZero();
    }

    @Test
    void maximumPublishedQuotaReleasesOneRangeAlongsideTheOtherWinner() {
        var f = fixture(1, 1, 230, Integer.MAX_VALUE);
        issuer.issueOnce();
        issuer.issueOnce();
        assertThat(order(f, 1).amountCents()).isEqualTo(230);
        var empty =
                draw.buckets(f.drop()).stream()
                        .filter(b -> b.size() == 0)
                        .findFirst()
                        .orElseThrow();
        var bucket =
                queries.backfill(f.drop()).buckets().stream()
                        .filter(b -> b.cursor().bucketKey().equals(empty.bucketKey()))
                        .findFirst()
                        .orElseThrow();
        assertThat(bucket.cursor().nextRank()).isEqualTo(2147483648L);
        assertThat(bucket.slots())
                .containsExactly(
                        new BackfillRepository.SlotState(1, Integer.MAX_VALUE, 0, "RELEASED"));
        assertThat(fcfs.releasedBySku(f.drop())).containsEntry(empty.skuId(), Integer.MAX_VALUE);
        assertThat(
                        consumer.handled(
                                new BackfillEvent(
                                        f.drop(), empty.bucketKey(), Integer.MAX_VALUE, 1)))
                .isTrue();
        assertThat(fcfs.backfillFinished(f.drop())).isTrue();
    }

    @Test
    void v1IssuedMarkerHasNoOrdersCursorsOrLost() {
        var f = fixture(1, 2, 230);
        String v1 =
                draw.pinnedSnapshot(f.drop())
                        .canonicalJson()
                        .replace("\"schemaVersion\":2", "\"schemaVersion\":1")
                        .replaceAll("\"priceCents\":[0-9]+,", "");
        update(
                "UPDATE fd_drop SET config_snapshot=?,config_hash=SHA2(?,256) WHERE id=?",
                v1,
                v1,
                f.drop());
        issuer.issueOnce();
        issuer.issueOnce();
        assertThat(backfill.issue(f.drop()).orElseThrow().winnerCount()).isZero();
        assertThat(backfill.cursors(f.drop())).isEmpty();
        assertThat(fcfs.backfillFinished(f.drop())).isTrue();
        assertThat(orders.users(f.drop())).isEmpty();
        assertThat(waitlist.lost(List.of(new WaitlistLookup.WaitlistKey(f.drop(), f.bucket(), 2))))
                .isEmpty();
    }

    @Test
    void callbacksOwnershipRefundRetryAndExpiry() throws Exception {
        var f = fixture(1, 1, 230);
        issuer.issueOnce();
        var o = order(f, 1);
        var a = payments.create(o.userId(), o.orderNo());
        var b = payments.create(o.userId(), o.orderNo());
        byte[] body = json.writeValueAsBytes(paid(a.paymentNo(), 230));
        var path = "/api/payments/callbacks/mock";
        mvc.perform(post(path).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        assertThat(orders.byId(o.id()).status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        byte[] wrong = json.writeValueAsBytes(paid(a.paymentNo(), 231));
        mvc.perform(
                        post(path)
                                .contentType("application/json")
                                .content(wrong)
                                .header("X-Mock-Signature", signer.sign(wrong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AMOUNT_MISMATCH"));
        for (int i = 0; i < 10; i++)
            mvc.perform(
                            post(path)
                                    .contentType("application/json")
                                    .content(body)
                                    .header("X-Mock-Signature", signer.sign(body)))
                    .andExpect(status().isOk());
        var token =
                tokens.issue(
                        new com.fairdrop.auth.LoginUser(
                                o.userId(), "买家", com.fairdrop.user.UserRole.USER));
        mvc.perform(
                        bearer(
                                post(
                                        "/api/mock-channel/payments/"
                                                + b.paymentNo()
                                                + "/succeed?repeat=0"),
                                token))
                .andExpect(status().isAccepted());
        org.awaitility.Awaitility.await()
                .until(() -> channel.query(b.paymentNo()) instanceof PaymentChannel.Receipt);
        update("UPDATE fd_payment SET next_query_at=NOW(3) WHERE payment_no=?", b.paymentNo());
        recovery.queryOnce();
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_refund WHERE order_id=? AND"
                                        + " reason='DUPLICATE_PAYMENT'",
                                o.id()))
                .isOne();
        channel.failNextRefunds(2);
        for (int i = 1; i <= 2; i++) {
            recovery.refundOnce();
            assertThat(
                            number(
                                    "SELECT attempts FROM fd_refund WHERE order_id=? AND"
                                            + " next_attempt_at>NOW(3)",
                                    o.id()))
                    .isEqualTo(i);
            update("UPDATE fd_refund SET next_attempt_at=NOW(3) WHERE order_id=?", o.id());
        }
        recovery.refundOnce();
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_refund WHERE order_id=? AND"
                                        + " status='SUCCEEDED'",
                                o.id()))
                .isOne();
        assertCode(() -> closing.forfeit(o.userId(), o.orderNo()), "ORDER_ALREADY_PAID");
        assertCode(() -> payments.create(o.userId() + 1, o.orderNo()), "ORDER_NOT_FOUND");
        var f2 = fixture(1, 1, 230);
        issuer.issueOnce();
        var expired = order(f2, 1);
        var p = payments.create(expired.userId(), expired.orderNo());
        update("UPDATE fd_order SET expire_at=NOW(3) WHERE id=?", expired.id());
        assertCode(() -> payments.create(expired.userId(), expired.orderNo()), "ORDER_NOT_PAYABLE");
        payments.onSucceeded(paid(p.paymentNo(), 230), Payment.NoticeSource.HTTP);
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_refund WHERE order_id=? AND"
                                        + " reason='PAID_AFTER_EXPIRE'",
                                expired.id()))
                .isOne();
        assertThat(closing.closeOne(expired.id())).isTrue();
    }

    static void assertCode(Runnable r, String code) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void outboxRollbackAndAtLeastOnceBrokerDelivery() {
        var f = fixture(1, 2, 100);
        issuer.issueOnce();
        var o = order(f, 1);
        update("UPDATE fd_order SET expire_at=NOW(3) WHERE id=?", o.id());
        doThrow(new IllegalStateException("模拟关单中断"))
                .doNothing()
                .when(faults)
                .afterCloseUpdate(f.drop());
        assertThatThrownBy(() -> closing.closeOne(o.id()))
                .isInstanceOf(IllegalStateException.class);
        tx.executeWithoutResult(
                st -> {
                    closing.closeOne(o.id());
                    st.setRollbackOnly();
                });
        assertThat(orders.byId(o.id()).status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(number("SELECT COUNT(*) FROM fd_outbox WHERE event_key LIKE ?", f.drop() + ":%"))
                .isZero();
        closing.closeOne(o.id());
        when(faults.extraCopies()).thenReturn(2);
        doThrow(new IllegalStateException("模拟确认后中断")).when(faults).afterRelayConfirm(f.drop());
        relay.relayOnce();
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_outbox WHERE status='NEW' AND event_key"
                                        + " LIKE ?",
                                f.drop() + ":%"))
                .isOne();
        doNothing().when(faults).afterRelayConfirm(f.drop());
        relay.relayOnce();
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(order(f, 2).slotRound()).isOne());
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_order WHERE drop_id=? AND slot_round=1",
                                f.drop()))
                .isOne();
    }

    @Test
    void backfillSkipsUsedRanksSerializesEachBucketAndHonorsDeadline() throws Exception {
        var f = fixture(2, 6, 120);
        issuer.issueOnce();
        var a = order(f, 1);
        var b = order(f, 2);
        assertThat(fcfs.backfillFinished(f.drop())).isFalse();
        tx.executeWithoutResult(
                st -> fcfs.create(fcfs.newOrderNo(), f.drop(), f.users().get(2), f.sku()));
        closing.forfeit(a.userId(), a.orderNo());
        closing.forfeit(b.userId(), b.orderNo());
        var first = new BackfillEvent(f.drop(), f.bucket(), 1, 1);
        var second = new BackfillEvent(f.drop(), f.bucket(), 2, 1);
        together(() -> consumer.handle(first), () -> consumer.handle(second));
        for (int i = 0; i < 3; i++) consumer.handle(first);
        var ranks =
                db.sql(
                                "SELECT bucket_rank FROM fd_order WHERE drop_id=? AND"
                                        + " source='BACKFILL' ORDER BY id")
                        .param(f.drop())
                        .query(Integer.class)
                        .list();
        assertThat(ranks).containsExactly(4, 5);
        var key = new WaitlistLookup.WaitlistKey(f.drop(), f.bucket(), 6);
        assertThat(waitlist.lost(List.of(key))).isEmpty();
        update("UPDATE fd_order_issue SET backfill_deadline=NOW(3) WHERE drop_id=?", f.drop());
        assertThat(waitlist.lost(List.of(key))).isEmpty();
        update(
                "UPDATE fd_order_issue SET backfill_deadline=NOW(3)-INTERVAL 15 SECOND WHERE"
                        + " drop_id=?",
                f.drop());
        assertThat(waitlist.lost(List.of(key))).containsExactly(key);
        for (int rank : List.of(4, 5)) {
            var o = order(f, rank);
            closing.forfeit(o.userId(), o.orderNo());
            consumer.handle(new BackfillEvent(f.drop(), f.bucket(), o.slotNo(), 2));
        }
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_slot_release WHERE drop_id=? AND"
                                        + " reason='DEADLINE_PASSED'",
                                f.drop()))
                .isEqualTo(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void lastWaitlistedOrderKeepsItsSlotUntilClosed(boolean pay) {
        var f = fixture(1, 2, 120);
        update(
                "INSERT INTO fd_draw_entry(drop_id,user_id,entry_ref,bucket_key) SELECT"
                    + " drop_id,user_id,entry_ref,bucket_key FROM fd_draw_result WHERE drop_id=?",
                f.drop());
        issuer.issueOnce();
        var winner = order(f, 1);
        closing.forfeit(winner.userId(), winner.orderNo());
        var event = new BackfillEvent(f.drop(), f.bucket(), 1, 1);
        consumer.handle(event);
        var last = order(f, 2);
        assertThat(last.status()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(fcfs.backfillFinished(f.drop())).isTrue();
        assertThat(drawQuery.find(last.userId(), f.drop()).drawResult().outcome())
                .isEqualTo("WAITLIST");
        assertThat(fcfs.releasedBySku(f.drop())).containsEntry(f.sku(), 0);

        if (pay) {
            var payment = payments.create(last.userId(), last.orderNo());
            payments.onSucceeded(paid(payment.paymentNo(), 120), Payment.NoticeSource.HTTP);
            assertThat(orders.byId(last.id()).status()).isEqualTo(OrderStatus.PAID);
        } else {
            update("UPDATE fd_order SET expire_at=NOW(3) WHERE id=?", last.id());
            assertThat(closing.closeOne(last.id())).isTrue();
            var closed = new BackfillEvent(f.drop(), f.bucket(), 1, 2);
            consumer.handle(closed);
            consumer.handle(closed);
        }
        consumer.handle(event);
        assertThat(fcfs.releasedBySku(f.drop())).containsEntry(f.sku(), pay ? 0 : 1);
        assertThat(drawQuery.find(last.userId(), f.drop()).drawResult().outcome())
                .isEqualTo("WAITLIST");
    }

    @Test
    void paymentFiftyMillisecondsBeforeExpirySurvivesTheNextScan() {
        var f = fixture(1, 1, 90);
        issuer.issueOnce();
        var o = order(f, 1);
        var receipt = paid(payments.create(o.userId(), o.orderNo()).paymentNo(), 90);
        tx.executeWithoutResult(
                st -> {
                    long now = db.sql("SELECT FLOOR(UNIX_TIMESTAMP())").query(Long.class).single();
                    try {
                        db.sql("SET timestamp=?").param(now).update();
                        update(
                                "UPDATE fd_order SET expire_at=NOW(3)+INTERVAL 50000 MICROSECOND"
                                    + " WHERE id=?",
                                o.id());
                        assertThat(closing.closeOne(o.id())).isFalse();
                        payments.onSucceeded(receipt, Payment.NoticeSource.HTTP);
                        var credited = orders.byId(o.id());
                        assertThat(credited.status()).isEqualTo(OrderStatus.PAID);
                        assertThat(Duration.between(credited.paidAt(), credited.expireAt()))
                                .isEqualTo(Duration.ofMillis(50));
                        db.sql("SET timestamp=?").param(now + 1).update();
                        assertThat(orders.now()).isAfter(credited.expireAt());
                        assertThat(closing.closeOne(o.id())).isFalse();
                        assertThat(orders.byId(o.id()).status()).isEqualTo(OrderStatus.PAID);
                    } finally {
                        db.sql("SET timestamp=DEFAULT").update();
                    }
                });
    }

    @Test
    void exactExpiryRacesWithPaymentAndForfeit() throws Exception {
        var f = fixture(1, 1, 90);
        // 每次创建独立的名额，以免上一轮的重试影响下一轮。
        issuer.issueOnce();
        // 回调要先写支付通知、读支付单。等双方都走到订单的条件 UPDATE，再开始 0–5 ms 窗口。
        record Race(long orderId, CyclicBarrier ready) {}
        var decision = new AtomicReference<Race>();
        Answer<Object> atDecision =
                call -> {
                    var race = decision.get();
                    if (race != null && race.orderId() == (long) call.getArgument(0))
                        race.ready().await(10, TimeUnit.SECONDS);
                    return call.callRealMethod();
                };
        doAnswer(atDecision).when(orders).credit(anyLong(), anyLong());
        doAnswer(atDecision).when(orders).timeout(anyLong());
        var setup = new TransactionTemplate(tx.getTransactionManager());
        setup.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        int earlyPaid = 0, nearPaid = 0, nearClosed = 0;
        for (int group = 0; group < 5; group++) {
            int rounds = group < 3 ? 200 : 100;
            for (int i = 0; i < rounds; i++) {
                int slot = 10 + group * 200 + i;
                long user = USERS.incrementAndGet();
                String no = OrderNumbers.order();
                orders.insert(
                        List.of(
                                new NewOrder(
                                        no,
                                        f.drop(),
                                        user,
                                        f.sku(),
                                        "DRAW",
                                        f.bucket(),
                                        slot,
                                        0,
                                        slot,
                                        90,
                                        1)));
                var order = orders.byNo(no, false).orElseThrow();
                var p = paid(payments.create(user, no).paymentNo(), 90);
                int delay =
                        switch (group) {
                            case 0, 3 -> -1;
                            case 1 -> 50;
                            case 2 -> ThreadLocalRandom.current().nextInt(6);
                            default -> 1000;
                        };
                Runnable setDeadline =
                        () -> update(
                                "UPDATE fd_order SET expire_at=TIMESTAMPADD(MICROSECOND,?,NOW(3)) WHERE"
                                        + " id=?",
                                delay * 1000,
                                order.id());
                if (group == 2) {
                    // 独立连接提交截止点，两个业务事务仍各自执行真实 SQL、争用同一行。
                    var ready = new CyclicBarrier(2,
                            () -> setup.executeWithoutResult(st -> setDeadline.run()));
                    decision.set(new Race(order.id(), ready));
                } else {
                    setDeadline.run();
                }
                if (group == 3)
                    together(() -> closing.closeOne(order.id()), () -> closing.forfeit(user, no));
                else if (group == 4)
                    together(
                            () -> payments.onSucceeded(p, Payment.NoticeSource.HTTP),
                            () -> {
                                try {
                                    closing.forfeit(user, no);
                                } catch (BizException e) {
                                    assertThat(e.code()).isEqualTo("ORDER_ALREADY_PAID");
                                }
                            });
                else
                    together(
                            () -> closing.closeOne(order.id()),
                            () -> payments.onSucceeded(p, Payment.NoticeSource.HTTP));
                decision.set(null);
                var result = orders.byId(order.id());
                // 两个语句可分别在到期前扫空、到期后收到钱，等下一次扫描收尾。
                if (result.status() == OrderStatus.PENDING_PAYMENT) {
                    assertThat(closing.closeOne(order.id())).isTrue();
                    result = orders.byId(order.id());
                }
                if (result.status() == OrderStatus.PAID) {
                    assertThat(result.paidAt()).isBefore(result.expireAt());
                    assertThat(closing.closeOne(order.id())).isFalse();
                    if (group == 1) earlyPaid++;
                    if (group == 2) nearPaid++;
                } else {
                    assertThat(
                                    group == 3
                                            || number(
                                                            "SELECT COUNT(*) FROM fd_refund WHERE"
                                                                    + " order_id=?",
                                                            order.id())
                                                    == 1)
                            .isTrue();
                    if (group == 2) nearClosed++;
                }
                if (group == 0 || group == 3)
                    assertThat(result.status())
                            .as("group=%s round=%s order=%s expireAt=%s paidAt=%s",
                                    group, i, order.id(), result.expireAt(), result.paidAt())
                            .isEqualTo(OrderStatus.CLOSED);
                assertThat(
                                number(
                                        "SELECT COUNT(*) FROM fd_outbox WHERE event_key=?",
                                        f.drop() + ":" + f.bucket() + ":" + slot + ":1"))
                        .isEqualTo(result.status() == OrderStatus.CLOSED ? 1 : 0);
            }
        }
        assertThat(earlyPaid).isPositive();
        assertThat(nearPaid).isPositive();
        assertThat(nearClosed).isPositive();
    }

    @Test
    void staleSnapshotCannotHideClosedOrderOrCommittedFcfsOrder() throws Exception {
        var f = fixture(1, 1, 100);
        issuer.issueOnce();
        var o = order(f, 1);
        var p = payments.create(o.userId(), o.orderNo());
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closer =
                CompletableFuture.runAsync(
                        () ->
                                tx.executeWithoutResult(
                                        s -> {
                                            closing.forfeit(o.userId(), o.orderNo());
                                            locked.countDown();
                                            await(release);
                                        }));
        await(locked);
        var connection = new CompletableFuture<Long>();
        var callback =
                CompletableFuture.runAsync(
                        () ->
                                tx.executeWithoutResult(
                                        s -> {
                                            assertThat(
                                                            orders.byNo(o.orderNo(), false)
                                                                    .orElseThrow()
                                                                    .status())
                                                    .isEqualTo(OrderStatus.PENDING_PAYMENT);
                                            connection.complete(
                                                    db.sql("SELECT CONNECTION_ID()")
                                                            .query(Long.class)
                                                            .single());
                                            payments.onSucceeded(
                                                    paid(p.paymentNo(), 100),
                                                    Payment.NoticeSource.HTTP);
                                        }));
        try {
            long id = connection.get(5, TimeUnit.SECONDS);
            // The closer holds this row. Wait until MySQL is executing the callback's credit
            // UPDATE.
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .until(
                            () ->
                                    db.sql("SHOW FULL PROCESSLIST")
                                            .query(
                                                    (rs, n) ->
                                                            rs.getLong("Id") == id
                                                                    && Objects.toString(
                                                                                    rs.getString(
                                                                                            "Info"),
                                                                                    "")
                                                                            .contains(
                                                                                    "paid_payment_id="))
                                            .list()
                                            .contains(true));
        } finally {
            release.countDown();
        }
        callback.get(5, TimeUnit.SECONDS);
        closer.get(5, TimeUnit.SECONDS);
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_refund WHERE order_id=? AND"
                                        + " reason='PAID_AFTER_CLOSE'",
                                o.id()))
                .isOne();
        assertThat(closing.forfeit(o.userId(), o.orderNo()).status()).isEqualTo(OrderStatus.CLOSED);
        String no = fcfs.newOrderNo();
        long user = USERS.incrementAndGet();
        assertThatThrownBy(() -> fcfs.create(no, f.drop(), user, f.sku()))
                .isInstanceOf(
                        org.springframework.transaction.IllegalTransactionStateException.class);
        tx.executeWithoutResult(
                s -> {
                    assertThat(orders.byUser(f.drop(), user, false)).isEmpty();
                    CompletableFuture.runAsync(
                                    () ->
                                            tx.executeWithoutResult(
                                                    t ->
                                                            assertThat(
                                                                            fcfs.create(
                                                                                    no, f.drop(),
                                                                                    user, f.sku()))
                                                                    .isInstanceOf(
                                                                            FcfsOrders.CreateResult
                                                                                    .Created
                                                                                    .class)))
                            .join();
                    assertThat(fcfs.create(no, f.drop(), user, f.sku()))
                            .isInstanceOf(FcfsOrders.CreateResult.AlreadyCreated.class);
                    assertThat(fcfs.create(fcfs.newOrderNo(), f.drop(), user, f.sku()))
                            .isEqualTo(new FcfsOrders.CreateResult.UserHasOtherOrder(no));
                    assertThat(s.isRollbackOnly()).isFalse();
                });
    }

    @Test
    void gateWaitsForBackfillTransactionEvenAfterDeadline() throws Exception {
        var f = fixture(1, 3, 100);
        assertThat(fcfs.backfillFinished(f.drop())).isFalse();
        issuer.issueOnce();
        var o = order(f, 1);
        closing.forfeit(o.userId(), o.orderNo());
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var consumerTx =
                CompletableFuture.runAsync(
                        () ->
                                tx.executeWithoutResult(
                                        s -> {
                                            consumer.handle(
                                                    new BackfillEvent(f.drop(), f.bucket(), 1, 1));
                                            held.countDown();
                                            await(release);
                                        }));
        await(held);
        try {
            update("UPDATE fd_order_issue SET backfill_deadline=NOW(3) WHERE drop_id=?", f.drop());
            var gate = CompletableFuture.supplyAsync(() -> fcfs.backfillFinished(f.drop()));
            assertThatThrownBy(() -> gate.get(100, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            release.countDown();
            assertThat(gate.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(fcfs.usersWithOrders(f.drop())).contains(f.users().get(1));
        } finally {
            release.countDown();
        }
        consumerTx.get(5, TimeUnit.SECONDS);
    }

    @Autowired org.springframework.amqp.core.AmqpAdmin amqp;
    @Autowired EventBroker broker;

    @Test
    void unclosedSlotGoesToDeadLettersWithoutCreatingOrder() {
        var f = fixture(1, 2, 300);
        issuer.issueOnce();
        var message = new BackfillEvent(f.drop(), f.bucket(), 1, 1);
        amqp.purgeQueue("fairdrop.backfill.dlq.test", false);
        broker.publish(new OutboxEvent(999, f.drop(), DrawJson.canonical(message)));
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(() -> broker.deadLetters() > 0);
        assertThat(orders.users(f.drop())).hasSize(1);
        amqp.purgeQueue("fairdrop.backfill.dlq.test", false);
    }

    @Autowired com.fairdrop.auth.TokenStore tokens;
    @Autowired OrderQueryService queries;
    @org.springframework.test.context.bean.override.mockito.MockitoBean PendingOrderSource pending;

    @Test
    void orderAndAdminHttpViewsExposeTheSameLifecycle() throws Exception {
        var f = fixture(1, 2, 1999);
        issuer.issueOnce();
        var o = order(f, 1);
        String owner = tokens.issue(new com.fairdrop.auth.LoginUser(
                o.userId(), "买家", com.fairdrop.user.UserRole.USER));
        String admin = tokens.issue(new com.fairdrop.auth.LoginUser(
                USERS.incrementAndGet(), "管理员", com.fairdrop.user.UserRole.ADMIN));
        String path = "/api/orders/" + o.orderNo();
        mvc.perform(bearer(get(path), admin)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mvc.perform(bearer(get(path), owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.amountCents").value(1999));
        var attempt = mvc.perform(bearer(post(path + "/payments"), owner))
                .andExpect(status().isCreated()).andReturn();
        String paymentNo = json.readTree(attempt.getResponse().getContentAsByteArray())
                .get("paymentNo").asText();
        for (int i = 0; i < 2; i++) {
            mvc.perform(bearer(post(path + "/forfeit"), owner)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CLOSED"))
                    .andExpect(jsonPath("$.closeReason").value("FORFEIT"));
        }
        payments.onSucceeded(paid(paymentNo, 1999), Payment.NoticeSource.HTTP);
        String dashboard = "/api/admin/drops/" + f.drop();
        mvc.perform(bearer(get(dashboard + "/orders"), owner)).andExpect(status().isForbidden());
        mvc.perform(bearer(get(dashboard + "/orders?status=CLOSED"), admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.counts.CLOSED").value(1))
                .andExpect(jsonPath("$.page.items[0].orderNo").value(o.orderNo()))
                .andExpect(jsonPath("$.page.items[0].payments[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.page.items[0].refunds[0].reason").value("PAID_AFTER_CLOSE"));
        mvc.perform(bearer(get(dashboard + "/backfill"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.deadLetters").isNumber())
                .andExpect(jsonPath("$.buckets.length()").value(2));

        update("UPDATE fd_drop SET skin='another' WHERE id=?", f.drop());
        mvc.perform(bearer(get("/api/orders/me"), owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.page.total").value(0));
        mvc.perform(bearer(get(dashboard + "/orders"), admin)).andExpect(status().isNotFound());
    }

    @Test
    void cashierOwnershipQueryFallbackAndPages() throws Exception {
        var f = fixture(1, 1, 230);
        issuer.issueOnce();
        var o = order(f, 1);
        var token =
                tokens.issue(
                        new com.fairdrop.auth.LoginUser(
                                o.userId(), "粉丝", com.fairdrop.user.UserRole.USER));
        var absent =
                tokens.issue(
                        new com.fairdrop.auth.LoginUser(
                                USERS.incrementAndGet(), "其他", com.fairdrop.user.UserRole.USER));
        var no = payments.create(o.userId(), o.orderNo()).paymentNo();
        String path = "/api/mock-channel/payments/" + no + "/succeed";
        mvc.perform(bearer(post(path), absent)).andExpect(status().isNotFound());
        mvc.perform(bearer(post(path + "?repeat=0"), token)).andExpect(status().isAccepted());
        org.awaitility.Awaitility.await()
                .until(() -> channel.query(no) instanceof PaymentChannel.Receipt);
        update("UPDATE fd_payment SET next_query_at=NOW(3) WHERE payment_no=?", no);
        recovery.queryOnce();
        assertThat(orders.byId(o.id()).status()).isEqualTo(OrderStatus.PAID);
        var first =
                db.sql("SELECT notified_at FROM fd_payment WHERE payment_no=?")
                        .param(no)
                        .query(LocalDateTime.class)
                        .single();
        byte[] replay = json.writeValueAsBytes(channel.query(no));
        mvc.perform(
                        post("/api/payments/callbacks/mock")
                                .contentType("application/json")
                                .content(replay)
                                .header("X-Mock-Signature", signer.sign(replay)))
                .andExpect(status().isOk());
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_payment WHERE payment_no=? AND"
                                    + " notified_at=? AND notified_via='QUERY'",
                                no,
                                first))
                .isOne();
        mvc.perform(
                        get("/api/orders/me?dropId=" + f.drop())
                                .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").isArray())
                .andExpect(jsonPath("$.page.items[0].skuName").value("甲"))
                .andReturn();
        var otherDrop = fixture(1, 1, 230);
        String anotherNo = fcfs.newOrderNo();
        tx.executeWithoutResult(
                st -> fcfs.create(anotherNo, otherDrop.drop(), o.userId(), otherDrop.sku()));
        when(pending.pending(o.userId()))
                .thenReturn(
                        List.of(
                                new PendingOrder(o.orderNo(), f.drop(), f.sku(), Instant.now()),
                                new PendingOrder(
                                        anotherNo,
                                        otherDrop.drop(),
                                        otherDrop.sku(),
                                        Instant.now()),
                                new PendingOrder("pending", f.drop(), f.sku(), Instant.now()),
                                new PendingOrder(
                                        "otherPending",
                                        otherDrop.drop(),
                                        otherDrop.sku(),
                                        Instant.now())));
        for (int page = 1; page <= 2; page++) {
            mvc.perform(bearer(get("/api/orders/me?page=" + page + "&size=1"), token))
                    .andExpect(
                            jsonPath("$.page.items[0].orderNo")
                                    .value(page == 1 ? anotherNo : o.orderNo()))
                    .andExpect(jsonPath("$.pending.length()").value(2))
                    .andExpect(jsonPath("$.pending[0].orderNo").value("pending"))
                    .andExpect(jsonPath("$.pending[1].orderNo").value("otherPending"));
        }
        mvc.perform(bearer(get("/api/orders/me?dropId=" + f.drop()), token))
                .andExpect(jsonPath("$.pending.length()").value(1))
                .andExpect(jsonPath("$.pending[0].status").value("CREATING"));
        update("UPDATE fd_drop SET skin='another' WHERE id=?", otherDrop.drop());
        mvc.perform(bearer(get("/api/orders/me"), token))
                .andExpect(jsonPath("$.pending.length()").value(1))
                .andExpect(jsonPath("$.pending[0].orderNo").value("pending"));
        assertThat(queries.admin(f.drop(), "PAID", 1, 5).refunds().pending()).isZero();
        assertThat(queries.backfill(f.drop()).buckets()).hasSize(2);
        var other = fixture(1, 1, 230);
        issuer.issueOnce();
        var uncharged = order(other, 1);
        var unknown = payments.create(uncharged.userId(), uncharged.orderNo()).paymentNo();
        update(
                "UPDATE fd_payment SET created_at=NOW(3)-INTERVAL 25 HOUR,next_query_at=NOW(3)"
                        + " WHERE payment_no=?",
                unknown);
        recovery.queryOnce();
        assertThat(
                        number(
                                "SELECT COUNT(*) FROM fd_payment WHERE payment_no=? AND"
                                        + " next_query_at IS NULL AND status='CREATED'",
                                unknown))
                .isOne();
    }
}
