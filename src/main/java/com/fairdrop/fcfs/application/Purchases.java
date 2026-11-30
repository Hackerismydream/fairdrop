package com.fairdrop.fcfs.application;

import com.fairdrop.common.BizException;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.*;
import com.fasterxml.jackson.annotation.JsonInclude;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.concurrent.*;

@Service
public class Purchases {
    public record Result(
            String result,
            String orderNo,
            long skuId,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean repeated) {}

    private final ActiveSales active;
    private final Transfers transfers;
    private final StockStore stock;
    private final OrderMessages messages;
    private final FcfsOrders orders;
    private final Duration timeout;

    Purchases(
            ActiveSales active,
            Transfers transfers,
            StockStore stock,
            OrderMessages messages,
            FcfsOrders orders,
            FcfsProperties props) {
        this.active = active;
        this.transfers = transfers;
        this.stock = stock;
        this.messages = messages;
        this.orders = orders;
        this.timeout = props.confirmTimeout();
    }

    public CompletableFuture<Result> buy(long drop, long user, long sku) {
        Sale sale = active.get(drop);
        if (sale == null) throw BizException.notFound("NO_ACTIVE_SALE", "没有进行中的场次");
        String no = orders.newOrderNo(), bucket = sale.bucket(user);
        for (int retry = 0; retry <= 3; retry++) {
            String value = stock.reserve(sale, user, sku, no);
            if (value.contains("|")) {
                var entry = Reservation.decode(sale, user, bucket, value);
                var r = entry.order();
                if (!entry.state().equals("R"))
                    return CompletableFuture.completedFuture(
                            new Result("PURCHASED", r.orderNo(), r.skuId(), true));
                return messages.publish(r)
                        .completeOnTimeout(false, timeout.toMillis(), TimeUnit.MILLISECONDS)
                        .handle(
                                (ack, error) -> {
                                    boolean confirmed = false;
                                    if (error == null && Boolean.TRUE.equals(ack))
                                        try {
                                            confirmed =
                                                    !stock.transition(r, "confirm", 0)
                                                            .equals("MISSING");
                                        } catch (RuntimeException unavailable) {
                                            org.slf4j.LoggerFactory.getLogger(Purchases.class)
                                                    .warn("抢购确认状态待查 {}", r.orderNo(), unavailable);
                                        }
                                    return new Result(
                                            confirmed ? "PURCHASED" : "PROCESSING",
                                            r.orderNo(),
                                            r.skuId(),
                                            false);
                                });
            }
            switch (value) {
                case "EMPTY" -> {
                    if (retry == 3) throw BizException.serviceBusy();
                    transfers.refill(sale, bucket, sku);
                }
                case "ALREADY_HAS_ORDER" ->
                        throw BizException.conflict(value, "你在这场已经有订单")
                                .with(
                                        "orderNo",
                                        orders.orderOf(user, drop)
                                                .map(OrderSummary::orderNo)
                                                .orElse(null));
                case "SALE_NOT_READY" -> throw BizException.unavailableWithRetry(value, "场次预热中");
                case "SALE_NOT_OPEN" ->
                        throw BizException.conflict(value, "尚未开售")
                                .with("opensAt", sale.opensAt().atOffset(Sale.OFFSET));
                case "SALE_CLOSED" -> throw BizException.conflict(value, "场次已停售");
                case "SALE_CANCELLED" -> throw BizException.conflict(value, "场次已取消");
                case "SKU_NOT_ON_SALE" -> throw BizException.conflict(value, "场次不出售这个款式");
                default -> throw new IllegalStateException("未知抢购结果 " + value);
            }
        }
        throw BizException.serviceBusy();
    }
}
