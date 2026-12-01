package com.fairdrop.fcfs.interfaces;

import com.fairdrop.fcfs.application.*;
import com.fairdrop.fcfs.domain.*;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.*;
import java.util.*;

@JsonInclude(JsonInclude.Include.NON_NULL)
record AdminSaleResponse(
        long saleId,
        String status,
        String phase,
        OffsetDateTime opensAt,
        OffsetDateTime closesAt,
        OffsetDateTime warmedAt,
        OffsetDateTime settledAt,
        int stockBuckets,
        int poolPercent,
        List<Sku> skus,
        Transfers transfers,
        String settleBlockedBy,
        @JsonInclude(JsonInclude.Include.ALWAYS) Integer deadLetters,
        List<Ledger.ManualItem> manualItems,
        List<Run> reconcileRuns) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Dashboard(
            boolean backfillFinished,
            OffsetDateTime backfillDeadline,
            String creationBlockedBy,
            List<SaleService.Stock> sellable,
            List<AdminSaleResponse> sales) {
        static Dashboard from(SaleViews.Dashboard view) {
            return new Dashboard(
                    view.backfillFinished(),
                    time(view.deadline()),
                    view.missingPrice() ? "DROP_HAS_NO_PRICE" : null,
                    view.sellable(),
                    view.sales().stream().map(AdminSaleResponse::from).toList());
        }
    }

    record Transfers(long started, long done) {}

    record Run(long skuId, String action, String reason, long diff, OffsetDateTime createdAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Bucket(String stockBucket, long initial, Long remaining) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Reservations(Long reserved, Long confirmed, Long persisting) {
        static Reservations from(Map<String, Long> counts) {
            return counts == null
                    ? new Reservations(null, null, null)
                    : new Reservations(
                            counts.getOrDefault("R", 0L),
                            counts.getOrDefault("C", 0L),
                            counts.getOrDefault("P", 0L));
        }
    }

    record Sku(
            long skuId,
            int restockQty,
            long quantity,
            List<Bucket> buckets,
            Reservations reservations,
            long liveOrders) {
        static Sku from(SaleViews.AdminSku item) {
            var sku = item.allocation();
            return new Sku(
                    sku.skuId(),
                    sku.restockQty(),
                    sku.quantity(),
                    item.buckets().stream()
                            .map(
                                    b ->
                                            new Bucket(
                                                    b.allocation().stockBucket(),
                                                    b.allocation().initialStock(),
                                                    b.remaining()))
                            .toList(),
                    Reservations.from(item.reservations()),
                    item.liveOrders());
        }
    }

    private static OffsetDateTime time(LocalDateTime local) {
        return local == null ? null : local.atOffset(Sale.OFFSET);
    }

    static AdminSaleResponse from(SaleViews.AdminSale view) {
        var s = view.sale();
        return new AdminSaleResponse(
                s.id(),
                s.status(),
                view.phase(),
                time(s.opensAt()),
                time(s.closesAt()),
                time(s.warmedAt()),
                time(s.settledAt()),
                s.stockBuckets(),
                s.poolPercent(),
                view.skus().stream().map(Sku::from).toList(),
                new Transfers(view.started(), view.done()),
                view.blockedBy(),
                view.deadLetters(),
                view.manual(),
                view.runs().stream()
                        .map(
                                a ->
                                        new Run(
                                                a.skuId(),
                                                a.action(),
                                                Objects.toString(a.reason(), ""),
                                                a.diff(),
                                                time(a.createdAt())))
                        .toList());
    }
}
