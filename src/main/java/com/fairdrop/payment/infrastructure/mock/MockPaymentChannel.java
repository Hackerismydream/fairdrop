package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.common.BizException;
import com.fairdrop.payment.application.OrderSummary;
import com.fairdrop.payment.domain.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@Profile("dev | test | bench")
@Component
public class MockPaymentChannel implements PaymentChannel {
    private static final class Attempt {
        final long drop, owner;
        final String no, txn;
        final int cents;
        final Instant expires;
        final AtomicInteger pending = new AtomicInteger(), retries = new AtomicInteger();
        Receipt scheduled;
        volatile Receipt succeeded;
        int callbacks;

        Attempt(String no, long drop, long owner, int cents, Instant expires) {
            this.no = no;
            this.drop = drop;
            this.owner = owner;
            this.cents = cents;
            this.expires = expires;
            txn = OrderNumbers.generate("MOCK", 20);
        }
    }

    private final ConcurrentMap<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final Map<String, RefundExecution> refunds = new HashMap<>();
    private final Map<String, Integer> refundCalls = new HashMap<>();
    private final AtomicInteger failFirst = new AtomicInteger();
    private final MockCallbackSender sender;
    private final OrderRepository clock;
    private final Optional<BenchFaults> faults;

    MockPaymentChannel(
            MockCallbackSender sender, OrderRepository clock, Optional<BenchFaults> faults) {
        this.sender = sender;
        this.clock = clock;
        this.faults = faults;
    }

    public void create(String no, long dropId, long userId, int amount, Instant expires) {
        attempts.putIfAbsent(no, new Attempt(no, dropId, userId, amount, expires));
    }

    public QueryResult query(String no) {
        var a = attempts.get(no);
        if (a == null) return Unpaid.UNKNOWN;
        return a.succeeded == null ? Unpaid.PENDING : a.succeeded;
    }

    String succeed(
            String no,
            long actor,
            boolean admin,
            long delay,
            int repeat,
            Long arriveAt,
            boolean force) {
        var a = attempts.get(no);
        if (a == null || (!admin && actor != a.owner))
            throw BizException.notFound("PAYMENT_NOT_FOUND", "支付不存在");
        if (delay < 0 || repeat < 0 || repeat > 10)
            throw BizException.badRequest("INVALID_REQUEST", "回调参数无效");
        long now = clock.now().toInstant(OrderSummary.OFFSET).toEpochMilli();
        long at = arriveAt == null ? Math.addExact(now, delay) : arriveAt;
        synchronized (a) {
            if (a.scheduled != null) return a.txn;
            Instant paid = Instant.ofEpochMilli(Math.max(now, at));
            if (!force && !paid.isBefore(a.expires))
                throw BizException.conflict("MOCK_EXPIRED", "支付已过期");
            a.scheduled = new Receipt(no, a.txn, a.cents, paid);
            a.callbacks = repeat;
            a.pending.incrementAndGet(); // 也要等 repeat=0 的渠道成功落账。
            sender.schedule(
                    () -> {
                        if (attempts.get(no) != a) return;
                        a.succeeded = a.scheduled;
                        a.pending.addAndGet(repeat);
                        for (int i = 0; i < repeat; i++)
                            sender.send(
                                    a.succeeded,
                                    () -> attempts.get(no) == a,
                                    a.retries::incrementAndGet,
                                    a.pending::decrementAndGet);
                        a.pending.decrementAndGet();
                    },
                    paid.toEpochMilli() - now);
            return a.txn;
        }
    }

    public record RefundEntry(
            String refundNo,
            String paymentNo,
            String channelTxnId,
            int amountCents,
            int calls,
            int failedAfterExecute) {}

    private record RefundExecution(long dropId, Refund refund, boolean acknowledgementLost) {
        RefundEntry entry(int calls) {
            return new RefundEntry(refund.refundNo(), refund.paymentNo(), refund.channelTxnId(),
                    refund.amountCents(), calls, acknowledgementLost ? 1 : 0);
        }
    }

    public record PaidEntry(
            String paymentNo,
            String channelTxnId,
            int amountCents,
            long succeededAtMs,
            int callbacks) {}

    public synchronized boolean refund(Refund r) {
        var attempt = attempts.get(r.paymentNo());
        if (attempt == null
                || attempt.succeeded == null
                || !attempt.txn.equals(r.channelTxnId())
                || attempt.cents != r.amountCents())
            throw new IllegalArgumentException("退款与成功支付不符 " + r.refundNo());
        var prior = refunds.get(r.refundNo());
        if (prior != null && !prior.refund().paymentNo().equals(r.paymentNo()))
            throw new IllegalArgumentException("退款号已绑定另一笔支付 " + r.refundNo());
        refundCalls.merge(r.refundNo(), 1, Integer::sum);
        if (prior != null) return true;
        if (failFirst.getAndUpdate(n -> Math.max(0, n - 1)) > 0) return false;
        var fault =
                faults.map(f -> f.refundFault(attempt.drop)).orElse(BenchFaults.RefundFault.NONE);
        if (fault == BenchFaults.RefundFault.SKIP) return false;
        refunds.put(r.refundNo(), new RefundExecution(attempt.drop, r, fault == BenchFaults.RefundFault.AFTER));
        return fault == BenchFaults.RefundFault.NONE;
    }

    public void failNextRefunds(int n) {
        failFirst.set(n);
    }

    public synchronized void reset() {
        attempts.clear();
        sender.clearQueue();
        refunds.clear();
        refundCalls.clear();
        failFirst.set(0);
    }

    synchronized Map<String, Object> ledger(long drop) {
        var scoped = attempts.values().stream().filter(a -> a.drop == drop).toList();
        var paid =
                scoped.stream()
                        .filter(a -> a.succeeded != null)
                        .map(
                                a ->
                                        new PaidEntry(
                                                a.no,
                                                a.txn,
                                                a.cents,
                                                a.succeeded.paidAt().toEpochMilli(),
                                                a.callbacks))
                        .toList();
        return Map.of(
                "dropId",
                drop,
                "payments",
                paid,
                "refunds",
                refunds.values().stream()
                        .filter(e -> e.dropId() == drop)
                        .map(e -> e.entry(refundCalls.get(e.refund().refundNo())))
                        .toList(),
                "callbacksPending",
                scoped.stream().mapToInt(a -> a.pending.get()).sum(),
                "callbackRetries",
                scoped.stream().mapToInt(a -> a.retries.get()).sum());
    }
}
