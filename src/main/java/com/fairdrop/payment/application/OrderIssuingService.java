package com.fairdrop.payment.application;

import com.fairdrop.draw.*;
import com.fairdrop.payment.domain.*;

import org.slf4j.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
public class OrderIssuingService {
    private final DrawOutcomes draw;
    private final OrderRepository orders;
    private final BackfillRepository backfill;
    private final PaymentProperties settings;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;

    public OrderIssuingService(
            DrawOutcomes draw,
            OrderRepository orders,
            BackfillRepository backfill,
            PaymentProperties settings,
            TransactionTemplate tx,
            ApplicationEventPublisher events) {
        this.draw = draw;
        this.orders = orders;
        this.backfill = backfill;
        this.settings = settings;
        this.tx = tx;
        this.events = events;
    }

    private static final Logger log = LoggerFactory.getLogger(OrderIssuingService.class);

    public void issueOnce() {
        var issued = backfill.issued();
        for (long id : draw.publishedDropIds()) {
            if (issued.contains(id)) continue;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    tx.executeWithoutResult(status -> issue(id));
                    break;
                } catch (DuplicateKeyException e) {
                    // 发售已被别的实例认领；随机订单号碰撞则用新事务重新生成整批。
                    if (backfill.issue(id).isPresent()) break;
                    if (attempt == 3) log.error("发订单遇到重复键 drop={}", id, e);
                } catch (RuntimeException e) {
                    log.error("发订单失败 drop={}", id, e);
                    break;
                }
            }
        }
    }

    private void issue(long id) {
        var snapshot = draw.pinnedSnapshot(id);
        if (snapshot.schemaVersion() == 1) {
            backfill.claim(id, 0, 0);
            return;
        }
        var buckets = draw.buckets(id);
        var winners = draw.winners(id);
        backfill.claim(id, winners.size(), settings.backfillWindow().toMillis());
        Map<String, DropConfigSnapshot.Sku> skus = new HashMap<>();
        snapshot.skus().forEach(s -> skus.put(DrawOutcomes.bucketKey(s.id()), s));
        for (var bucket : buckets) {
            backfill.addCursor(id, bucket.bucketKey(), bucket.quota(), bucket.size());
            if (bucket.size() < bucket.quota()) {
                int first = bucket.size() + 1;
                int count = bucket.quota() - bucket.size();
                backfill.release(id, bucket.bucketKey(), first, count, null, "WAITLIST_EXHAUSTED");
                events.publishEvent(
                        new SlotReleased(
                                id, bucket.bucketKey(), first, count, "WAITLIST_EXHAUSTED"));
            }
        }
        List<NewOrder> batch = new ArrayList<>(500);
        for (var winner : winners) {
            var sku = skus.get(winner.bucketKey());
            batch.add(
                    new NewOrder(
                            OrderNumbers.order(),
                            id,
                            winner.userId(),
                            sku.id(),
                            "DRAW",
                            winner.bucketKey(),
                            winner.bucketRank(),
                            0,
                            winner.bucketRank(),
                            sku.priceCents(),
                            snapshot.paymentWindowMinutes()));
            if (batch.size() == 500) {
                orders.insert(batch);
                batch.clear();
            }
        }
        orders.insert(batch);
    }
}
