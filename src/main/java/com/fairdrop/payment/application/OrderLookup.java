package com.fairdrop.payment.application;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.payment.domain.*;

import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderLookup {
    private final OrderRepository orders;
    private final DrawOutcomes draw;
    private final DropQueryService drops;
    private final BackfillRepository backfill;

    public OrderLookup(
            OrderRepository orders,
            DrawOutcomes draw,
            DropQueryService drops,
            BackfillRepository backfill) {
        this.orders = orders;
        this.draw = draw;
        this.drops = drops;
        this.backfill = backfill;
    }

    static BizException missing() {
        return BizException.notFound("ORDER_NOT_FOUND", "订单不存在");
    }

    public OrderSummary myOrder(long userId, String orderNo) {
        return summary(
                orders.byNo(orderNo, false)
                        .filter(o -> o.userId() == userId)
                        .orElseThrow(OrderLookup::missing));
    }

    /** 调用方持有事务至提货码绑定完成。PAID 是支付模块的终态。 */
    public String lockPaidWinner(long userId, String orderNo) {
        var order = orders.lockOwned(orderNo,userId).orElseThrow(OrderLookup::missing);
        drops.requireInActiveSkin(order.dropId());
        if (order.status() != OrderStatus.PAID || "FCFS".equals(order.source())) {
            throw BizException.conflict("PICKUP_UNAVAILABLE", "只有已支付的中签订单可领取提货码");
        }
        return order.orderNo();
    }

    public List<OrderSummary> myOrders(long userId) {
        return summaries(orders.page(drops.listedIdsInActiveSkin(), userId, null, 0, Integer.MAX_VALUE));
    }

    record Display(String title, Map<Long, String> skuNames, LocalDateTime deadline) {}

    Display display(long dropId) {
        var title = drops.requireInActiveSkin(dropId).getTitle();
        var skuNames =
                draw.pinnedSnapshot(dropId).skus().stream()
                        .collect(Collectors.toMap(s -> s.id(), s -> s.name()));
        var deadline = backfill.issue(dropId).map(Issue::backfillDeadline).orElse(null);
        return new Display(title, skuNames, deadline);
    }

    OrderSummary summary(Order o) {
        return summary(o, display(o.dropId()), orders.now());
    }

    List<OrderSummary> summaries(List<Order> rows) {
        var cache = new HashMap<Long, Display>();
        var now = orders.now();
        return rows.stream()
                .map(o -> summary(o, cache.computeIfAbsent(o.dropId(), this::display), now))
                .toList();
    }

    private OrderSummary summary(Order o, Display display, LocalDateTime now) {
        return new OrderSummary(
                o.orderNo(),
                o.dropId(),
                display.title(),
                o.skuId(),
                display.skuNames().get(o.skuId()),
                o.source(),
                o.slotRound(),
                o.amountCents(),
                o.status(),
                o.expireAt(),
                o.paidAt(),
                o.closedAt(),
                o.closeReason(),
                o.slotNo() == null ? null : display.deadline(),
                now);
    }
}
