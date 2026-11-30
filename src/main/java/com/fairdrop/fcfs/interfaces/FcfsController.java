package com.fairdrop.fcfs.interfaces;

import com.fairdrop.auth.*;
import com.fairdrop.fcfs.application.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.DeferredResult;

import java.time.Instant;
import java.util.*;

@RestController
public class FcfsController {
    private final SaleViews views;
    private final SaleService sales;
    private final Purchases purchases;
    private final Reconciliation reconcile;
    private final FcfsProperties props;

    FcfsController(
            SaleViews views,
            SaleService sales,
            Purchases purchases,
            Reconciliation reconcile,
            FcfsProperties props) {
        this.views = views;
        this.sales = sales;
        this.purchases = purchases;
        this.reconcile = reconcile;
        this.props = props;
    }

    @PublicApi
    @GetMapping("/api/drops/{drop}/fcfs")
    public Object current(@PathVariable long drop) {
        return views.visible(drop);
    }

    @GetMapping("/api/drops/{drop}/fcfs/me")
    public Object me(@PathVariable long drop) {
        return views.me(drop, UserContext.require().id());
    }

    record Buy(@NotNull @Positive Long skuId) {}

    @PostMapping("/api/drops/{drop}/fcfs/purchases")
    public DeferredResult<ResponseEntity<?>> buy(
            @PathVariable long drop, @RequestBody @Valid Buy body) {
        var response = new DeferredResult<ResponseEntity<?>>();
        purchases
                .buy(drop, UserContext.require().id(), body.skuId())
                .whenComplete(
                        (r, e) -> {
                            if (e != null) response.setErrorResult(e);
                            else
                                response.setResult(
                                        ResponseEntity.status(
                                                        r.result().equals("PURCHASED") ? 200 : 202)
                                                .body(r));
                        });
        return response;
    }

    record Restock(@NotNull Long skuId, @NotNull @Min(0) @Max(1000000) Integer quantity) {}

    record Create(
            @NotNull Instant opensAt,
            @NotNull Instant closesAt,
            Integer stockBuckets,
            Integer poolPercent,
            @NotNull List<@NotNull @Valid Restock> restocks) {}

    @GetMapping("/api/admin/drops/{drop}/fcfs")
    public Object dashboard(@PathVariable long drop) {
        return views.dashboard(drop);
    }

    @PostMapping("/api/admin/drops/{drop}/fcfs-sales")
    @ResponseStatus(HttpStatus.CREATED)
    public Object create(@PathVariable long drop, @RequestBody @Valid Create c) {
        var quantities = new HashMap<Long, Integer>();
        for (var r : c.restocks())
            if (quantities.put(r.skuId(), r.quantity()) != null) throw SaleService.invalid();
        long id =
                sales.create(
                        drop,
                        UserContext.require().id(),
                        c.opensAt(),
                        c.closesAt(),
                        Objects.requireNonNullElse(c.stockBuckets(), props.defaultStockBuckets()),
                        Objects.requireNonNullElse(c.poolPercent(), props.defaultPoolPercent()),
                        quantities);
        return detail(id);
    }

    @GetMapping("/api/admin/fcfs-sales/{id}")
    public Object detail(@PathVariable long id) {
        return views.admin(sales.require(id));
    }

    @PostMapping("/api/admin/fcfs-sales/{id}/cancel")
    public Object cancel(@PathVariable long id) {
        views.cancel(id);
        return detail(id);
    }

    @PostMapping("/api/admin/fcfs-sales/{id}/reconcile")
    public Object reconcile(@PathVariable long id) {
        return reconcile.run(sales.requireActive(id));
    }
}
