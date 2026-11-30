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
                var t = start(sale, sku, source, bucket);
                if (finish(t) > 0) return;
            }
            stock.soldOutBriefly(id, sku);
            throw soldOut();
        } finally {
            stock.unlock(id, bucket, sku, token);
        }
    }

    private StockStore.Transfer start(Sale sale, long sku, String source, String target) {
        long minimum = 0;
        for (int attempt = 0; attempt < 3; attempt++) {
            var seq = stock.nextSequence(sale, target, minimum);
            String no = sale.id() + ":" + sku + ":" + target + ":" + seq;
            var t = new StockStore.Transfer(no, sale.id(), sku, source, target, batch);
            if (sales.start(t)) return t;
            // 切主可能回退了 xseq；绝不把上一次的取货凭据当成新调拨。
            minimum = sales.lastSequence(sale.id(), target);
        }
        throw BizException.serviceBusy();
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
