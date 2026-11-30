package com.fairdrop.payment.application;

import com.fairdrop.common.BizException;
import com.fairdrop.payment.domain.*;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class OrderClosingService implements ForfeitService {
    private final OrderRepository orders;
    private final OutboxRepository outbox;
    private final PaymentFaults faults;
    private final ApplicationEventPublisher events;
    private final OrderLookup lookup;

    public OrderClosingService(
            OrderRepository orders,
            OutboxRepository outbox,
            PaymentFaults faults,
            ApplicationEventPublisher events,
            OrderLookup lookup) {
        this.orders = orders;
        this.outbox = outbox;
        this.faults = faults;
        this.events = events;
        this.lookup = lookup;
    }

    @Transactional
    public boolean closeOne(long id) {
        if (!orders.timeout(id)) return false;
        var order = orders.byId(id);
        faults.afterCloseUpdate(order.dropId());
        closed(order);
        return true;
    }

    @Transactional
    public OrderSummary forfeit(long userId, String no) {
        boolean changed = orders.forfeit(userId, no);
        var order =
                orders.byNo(no, true)
                        .filter(o -> o.userId() == userId)
                        .orElseThrow(OrderLookup::missing);
        if (changed) closed(order);
        if (order.status() == OrderStatus.PAID)
            throw BizException.conflict("ORDER_ALREADY_PAID", "已付款订单不能放弃");
        return lookup.summary(order);
    }

    private void closed(Order order) {
        if (order.slotRound() != null)
            outbox.append(
                    new BackfillEvent(
                            order.dropId(),
                            order.bucketKey(),
                            order.slotNo(),
                            order.slotRound() + 1));
        events.publishEvent(
                new OrderClosed(
                        order.id(),
                        order.dropId(),
                        order.userId(),
                        order.skuId(),
                        order.source(),
                        order.closeReason()));
    }
}
