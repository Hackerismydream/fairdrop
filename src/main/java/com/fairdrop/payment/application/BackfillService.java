package com.fairdrop.payment.application;

import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.payment.domain.*;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class BackfillService {
    private final BackfillRepository backfill;
    private final OrderRepository orders;
    private final DrawOutcomes draw;
    private final ApplicationEventPublisher events;

    public BackfillService(
            BackfillRepository backfill,
            OrderRepository orders,
            DrawOutcomes draw,
            ApplicationEventPublisher events) {
        this.backfill = backfill;
        this.orders = orders;
        this.draw = draw;
        this.events = events;
    }

    public boolean handled(BackfillEvent event) {
        return backfill.round(event, event.nextRound()).isPresent() || backfill.released(event);
    }

    @Transactional
    public void handle(BackfillEvent e) {
        long drop = e.dropId();
        String bucket = e.bucketKey();
        // 必须先取得排他锁，再建立一致性读快照和采样数据库时钟。
        var cursor = backfill.lock(drop, bucket);
        if (handled(e)) return;
        var previous = backfill.round(e, e.nextRound() - 1).orElseThrow();
        if (previous.status() != OrderStatus.CLOSED) throw new IllegalStateException("上一轮订单仍然有效");
        String reason =
                backfill.deadlinePassed(drop) ? "DEADLINE_PASSED" : cursor.exhaustedReason();
        if (reason == null) {
            for (long next = cursor.nextRank(); next <= cursor.lastRank(); next++) {
                int rank = Math.toIntExact(next);
                long user = draw.userAt(drop, bucket, rank).orElseThrow();
                backfill.advance(drop, bucket, next + 1);
                if (orders.byUser(drop, user, false).isPresent()) continue;
                var snapshot = draw.pinnedSnapshot(drop);
                var sku =
                        snapshot.skus().stream()
                                .filter(s -> s.id() == previous.skuId())
                                .findFirst()
                                .orElseThrow();
                for (int attempt = 1; ; attempt++) {
                    String orderNo = OrderNumbers.order();
                    try {
                        orders.insert(
                                List.of(
                                        new NewOrder(
                                                orderNo,
                                                drop,
                                                user,
                                                sku.id(),
                                                "BACKFILL",
                                                bucket,
                                                e.slotNo(),
                                                e.nextRound(),
                                                rank,
                                                sku.priceCents(),
                                                snapshot.paymentWindowMinutes())));
                        break;
                    } catch (DuplicateKeyException collision) {
                        if (attempt == 3 || orders.byNo(orderNo, true).isEmpty()) throw collision;
                    }
                }
                if (rank == cursor.lastRank()) backfill.exhaust(drop, bucket, "WAITLIST_EXHAUSTED");
                return;
            }
            reason = "WAITLIST_EXHAUSTED";
        }
        backfill.exhaust(drop, bucket, reason);
        backfill.release(drop, bucket, e.slotNo(), 1, e.nextRound() - 1, reason);
        events.publishEvent(new SlotReleased(drop, bucket, e.slotNo(), 1, reason));
    }
}
