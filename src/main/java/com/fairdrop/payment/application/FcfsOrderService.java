package com.fairdrop.payment.application;

import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.payment.domain.*;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class FcfsOrderService implements FcfsOrders {
    private final BackfillRepository backfill;
    private final OrderRepository orders;
    private final DrawOutcomes draw;
    private final OrderLookup lookup;

    public FcfsOrderService(
            BackfillRepository backfill,
            OrderRepository orders,
            DrawOutcomes draw,
            OrderLookup lookup) {
        this.backfill = backfill;
        this.orders = orders;
        this.draw = draw;
        this.lookup = lookup;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public boolean backfillFinished(long dropId) {
        if (!backfill.gateOpen(dropId)) return false;
        backfill.awaitInFlight(dropId);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public List<Long> usersWithOrders(long dropId) {
        return orders.users(dropId);
    }

    public Optional<java.time.LocalDateTime> backfillDeadline(long dropId) {
        return backfill.issue(dropId).map(Issue::backfillDeadline);
    }

    public Map<Long, Integer> releasedBySku(long dropId) {
        var counts = new HashMap<Long, Integer>();
        for (var s : draw.pinnedSnapshot(dropId).skus())
            counts.put(s.id(), backfill.releaseCount(dropId, DrawOutcomes.bucketKey(s.id())));
        return counts;
    }

    public Map<Long, Integer> liveFcfsOrdersBySku(long dropId) {
        return orders.liveFcfs(dropId);
    }

    public Set<String> liveOrderNumbers(long dropId) { return orders.liveFcfsNumbers(dropId); }

    public String newOrderNo() {
        return OrderNumbers.order();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public CreateResult create(String orderNo, long dropId, long userId, long skuId) {
        var existing = orders.byUser(dropId, userId, false);
        if (existing.isPresent()) return duplicate(existing.get(), orderNo);
        var snapshot = draw.pinnedSnapshot(dropId);
        var sku = snapshot.skus().stream().filter(s -> s.id() == skuId).findFirst().orElseThrow();
        if (sku.priceCents() == null)
            throw com.fairdrop.common.BizException.conflict("DROP_HAS_NO_PRICE", "发布快照没有价格");
        try {
            orders.insert(
                    List.of(
                            new NewOrder(
                                    orderNo,
                                    dropId,
                                    userId,
                                    skuId,
                                    "FCFS",
                                    null,
                                    null,
                                    null,
                                    null,
                                    sku.priceCents(),
                                    snapshot.paymentWindowMinutes())));
        } catch (DuplicateKeyException e) {
            return duplicate(orders.byUser(dropId, userId, true).orElseThrow(() -> e), orderNo);
        }
        return new CreateResult.Created(orders.byNo(orderNo, true).orElseThrow().id());
    }

    private CreateResult duplicate(Order o, String no) {
        return o.orderNo().equals(no)
                ? new CreateResult.AlreadyCreated(o.id())
                : new CreateResult.UserHasOtherOrder(o.orderNo());
    }

    public Optional<OrderSummary> orderOf(long userId, long dropId) {
        return orders.byUser(dropId, userId, false).map(lookup::summary);
    }
}
