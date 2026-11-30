package com.fairdrop.fcfs.application;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.drop.*;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.FcfsOrders;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.time.*;
import java.util.*;

@Service
public class SaleService {
    private final SaleRepository sales;
    private final DropQueryService drops;
    private final DrawOutcomes draw;
    private final FcfsOrders orders;
    private final DropStateService state;
    private final Duration lead;

    SaleService(
            SaleRepository sales,
            DropQueryService drops,
            DrawOutcomes draw,
            FcfsOrders orders,
            DropStateService state,
            FcfsProperties props) {
        this.sales = sales;
        this.drops = drops;
        this.draw = draw;
        this.orders = orders;
        this.state = state;
        this.lead = props.minLead();
    }

    public record Stock(
            long skuId,
            String skuName,
            long released,
            long restocked,
            long liveOrders,
            long sellable) {}

    public List<Stock> quantities(long drop) {
        var released = orders.releasedBySku(drop);
        var live = orders.liveFcfsOrdersBySku(drop);
        return draw.pinnedSnapshot(drop).skus().stream()
                .map(
                        s -> {
                            long r = released.getOrDefault(s.id(), 0),
                                    used = live.getOrDefault(s.id(), 0L),
                                    added = sales.restocked(drop, s.id());
                            return new Stock(
                                    s.id(),
                                    s.name(),
                                    r,
                                    added,
                                    used,
                                    StockBuckets.sellable(r, added, used));
                        })
                .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long create(
            long drop,
            long admin,
            Instant opens,
            Instant closes,
            int buckets,
            int percent,
            Map<Long, Integer> restocks) {
        state.lockForUpdate(drop);
        if (drops.requireInActiveSkin(drop).getStatus() != DropStatus.DRAWN)
            throw BizException.conflict("DROP_NOT_DRAWN", "抽签结果尚未公布");
        if (draw.pinnedSnapshot(drop).schemaVersion() == 1)
            throw BizException.conflict("DROP_HAS_NO_PRICE", "发布快照没有价格");
        if (!orders.backfillFinished(drop))
            throw BizException.conflict("BACKFILL_NOT_FINISHED", "候补递补尚未结束")
                    .with(
                            "backfillDeadline",
                            orders.backfillDeadline(drop)
                                    .map(d -> d.atOffset(Sale.OFFSET))
                                    .orElse(null));
        if (sales.history(drop).stream().anyMatch(s -> s.status().equals("ACTIVE")))
            throw BizException.conflict("SALE_ALREADY_ACTIVE", "已有场次尚未结算");
        var duration = Duration.between(opens, closes);
        if (opens.isBefore(drops.now().toInstant(Sale.OFFSET).plus(lead))
                || duration.compareTo(Duration.ofMinutes(1)) < 0
                || duration.compareTo(Duration.ofDays(1)) > 0
                || buckets < 1
                || buckets > 32
                || percent < 0
                || percent > 50) throw invalid();
        var stocks = quantities(drop);
        if (!stocks.stream().map(Stock::skuId).toList().containsAll(restocks.keySet())
                || restocks.values().stream().anyMatch(q -> q < 0 || q > 1000000)) throw invalid();
        if (stocks.stream().noneMatch(s -> s.sellable() + restocks.getOrDefault(s.skuId(), 0) > 0))
            throw BizException.conflict("NOTHING_TO_SELL", "没有可售的名额");
        long id =
                sales.create(
                        drop,
                        LocalDateTime.ofInstant(opens, Sale.OFFSET),
                        LocalDateTime.ofInstant(closes, Sale.OFFSET),
                        buckets,
                        percent,
                        admin);
        for (var s : stocks) {
            int added = restocks.getOrDefault(s.skuId(), 0);
            long quantity = Math.addExact(s.sellable(), added);
            sales.addSku(
                    id,
                    new SaleRepository.Sku(s.skuId(), added, quantity, 0),
                    StockBuckets.distribute(quantity, buckets, percent));
        }
        return id;
    }

    public static BizException invalid() {
        return BizException.badRequest("INVALID_REQUEST", "请检查场次时间、款式及补货数量");
    }

    public Sale require(long id) {
        var s = sales.sale(id).orElseThrow(() -> BizException.notFound("SALE_NOT_FOUND", "场次不存在"));
        drops.requireInActiveSkin(s.dropId());
        return s;
    }

    public Sale requireActive(long id) {
        var s = require(id);
        if (!s.status().equals("ACTIVE")) throw BizException.conflict("SALE_SETTLED", "场次已结算");
        return s;
    }
}
