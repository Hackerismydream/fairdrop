package com.fairdrop.payment.application;

import com.fairdrop.common.*;
import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.payment.domain.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class OrderQueryService {
    private final OrderLookup lookup;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final BackfillRepository backfill;
    private final EventBroker broker;
    private final Optional<PendingOrderSource> pendingSource;
    private final DropQueryService drops;

    public OrderQueryService(
            OrderLookup lookup,
            OrderRepository orders,
            PaymentRepository payments,
            BackfillRepository backfill,
            EventBroker broker,
            Optional<PendingOrderSource> pendingSource,
            DropQueryService drops) {
        this.lookup = lookup;
        this.orders = orders;
        this.payments = payments;
        this.backfill = backfill;
        this.broker = broker;
        this.pendingSource = pendingSource;
        this.drops = drops;
    }

    public record Pending(PendingOrder order, String dropTitle, String skuName) {}

    public record MyPage(List<Pending> pending, PageResult<OrderSummary> page) {}

    public record Detail(
            OrderSummary order,
            long userId,
            Integer bucketRank,
            Integer slotNo,
            List<Payment> payments,
            List<PaymentRepository.RefundState> refunds) {}

    public record AdminPage(
            Map<String, Long> counts,
            PaymentRepository.RefundCounts refunds,
            PageResult<Detail> page) {}

    public record Bucket(
            Cursor cursor,
            String skuName,
            int released,
            List<BackfillRepository.SlotState> slots) {}

    public record Backfill(Issue issue, List<Bucket> buckets, int deadLetters) {}

    @Transactional(readOnly = true)
    public MyPage myPage(long userId, Long dropId, int page, int size) {
        checkPage(page, size);
        var scope = dropId == null ? drops.listedIdsInActiveSkin()
                : drops.statusesInActiveSkin(List.of(dropId)).keySet();
        var list = orders.page(scope, userId, null, PageResult.offsetOf(page, size), size);
        var reservations =
                pendingSource.map(s -> s.pending(userId)).orElseGet(List::of).stream()
                        .filter(p -> scope.contains(p.dropId()))
                        .toList();
        var persisted =
                orders.persistedNumbers(
                        userId, reservations.stream().map(PendingOrder::orderNo).toList());
        var pending =
                reservations.stream()
                        .filter(p -> !persisted.contains(p.orderNo()))
                        .map(
                                p -> {
                                    var display = lookup.display(p.dropId());
                                    return new Pending(
                                            p, display.title(), display.skuNames().get(p.skuId()));
                                })
                        .toList();
        return new MyPage(
                pending,
                new PageResult<>(
                        lookup.summaries(list), orders.count(scope, userId, null), page, size));
    }

    @Transactional(readOnly = true)
    public AdminPage admin(long dropId, String status, int page, int size) {
        drops.requireInActiveSkin(dropId);
        checkPage(page, size);
        var counts = new LinkedHashMap<String, Long>();
        for (var st : OrderStatus.values())
            counts.put(st.name(), orders.count(List.of(dropId), null, st.name()));
        if (status != null && !counts.containsKey(status))
            throw BizException.badRequest("INVALID_REQUEST", "订单状态无效");
        var rows = orders.page(List.of(dropId), null, status, PageResult.offsetOf(page, size), size);
        var summaries = lookup.summaries(rows);
        var ids = rows.stream().map(Order::id).toList();
        var attempts = payments.payments(ids);
        var refunds = payments.refunds(ids);
        var items = new ArrayList<Detail>();
        for (int i = 0; i < rows.size(); i++) {
            var o = rows.get(i);
            items.add(
                    new Detail(
                            summaries.get(i),
                            o.userId(),
                            o.bucketRank(),
                            o.slotNo(),
                            attempts.getOrDefault(o.id(), List.of()),
                            refunds.getOrDefault(o.id(), List.of())));
        }
        long total =
                status == null
                        ? counts.values().stream().mapToLong(Long::longValue).sum()
                        : counts.get(status);
        return new AdminPage(
                counts, payments.counts(dropId), new PageResult<>(items, total, page, size));
    }

    public Backfill backfill(long dropId) {
        drops.requireInActiveSkin(dropId);
        var issue =
                backfill.issue(dropId)
                        .orElseThrow(() -> BizException.notFound("ORDERS_NOT_ISSUED", "尚未发订单"));
        var names = lookup.display(dropId).skuNames();
        var namesByBucket = new HashMap<String, String>();
        names.forEach((id, name) -> namesByBucket.put(DrawOutcomes.bucketKey(id), name));
        var buckets =
                backfill.cursors(dropId).stream()
                        .map(
                                c ->
                                        new Bucket(
                                                c,
                                                namesByBucket.get(c.bucketKey()),
                                                backfill.releaseCount(dropId, c.bucketKey()),
                                                backfill.slots(dropId, c.bucketKey())))
                        .toList();
        return new Backfill(issue, buckets, broker.deadLetters());
    }

    private static void checkPage(int page, int size) {
        if (page < 1 || size < 1 || size > 50)
            throw BizException.badRequest("INVALID_REQUEST", "页码从 1 开始，每页 1 到 50 张订单");
    }
}
