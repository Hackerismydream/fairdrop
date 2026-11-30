package com.fairdrop.fcfs.application;

import com.fairdrop.common.BizException;
import com.fairdrop.fcfs.domain.*;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
class Transfers {
    private final StockStore stock;
    private final SaleRepository sales;
    private final int batch;

    Transfers(StockStore stock, SaleRepository sales, FcfsProperties props) {
        this.stock = stock;
        this.sales = sales;
        this.batch = props.transferBatch();
    }

    void refill(Sale sale, String bucket, long sku) {
        long id = sale.id();
        if (stock.soldOut(id, sku)) throw soldOut();
        String token = UUID.randomUUID().toString();
        if (!stock.lock(id, bucket, sku, token)) {
            for (int i = 0; i < 10; i++) {
                if (stock.soldOut(id, sku)) throw soldOut();
                if (Objects.requireNonNullElse(stock.remaining(id, bucket, sku), 0L) > 0) return;
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw BizException.serviceBusy();
                }
            }
            throw stock.soldOut(id, sku) ? soldOut() : BizException.serviceBusy();
        }
        try {
            if (Objects.requireNonNullElse(stock.remaining(id, bucket, sku), 0L) > 0) return;
            for (String source :
                    StockBuckets.sources(sale.stockBuckets(), Integer.parseInt(bucket))) {
                if (Objects.requireNonNullElse(stock.remaining(id, source, sku), 0L) == 0) continue;
                // A durable random identity cannot collide with an earlier transfer after Redis
                // rollback.
                var t =
                        new StockStore.Transfer(
                                UUID.randomUUID().toString(), id, sku, source, bucket, batch);
                sales.start(t);
                if (finish(t) > 0) return;
            }
            stock.soldOutBriefly(id, sku);
            throw soldOut();
        } finally {
            stock.unlock(id, bucket, sku, token);
        }
    }

    long finish(StockStore.Transfer t) {
        long n = stock.take(t);
        if (n > 0) stock.give(t, n);
        sales.done(t.transferNo(), n);
        return n;
    }

    BizException soldOut() {
        return BizException.conflict("SOLD_OUT", "卖完了");
    }
}
