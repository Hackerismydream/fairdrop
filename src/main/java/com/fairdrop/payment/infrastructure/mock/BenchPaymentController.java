package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.drop.DropQueryService;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.OrderRepository;

import jakarta.validation.Valid;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@Profile("bench")
@RequestMapping("/api/admin/bench")
public class BenchPaymentController {
    private final org.springframework.jdbc.core.simple.JdbcClient db;
    private final PaymentService payments;
    private final OrderRepository orders;
    private final MockPaymentChannel channel;
    private final BenchFaults faults;
    private final DropQueryService drops;

    BenchPaymentController(
            org.springframework.jdbc.core.simple.JdbcClient db,
            PaymentService payments,
            OrderRepository orders,
            MockPaymentChannel channel,
            BenchFaults faults,
            DropQueryService drops) {
        this.db = db;
        this.payments = payments;
        this.orders = orders;
        this.channel = channel;
        this.faults = faults;
        this.drops = drops;
    }

    public record Created(String orderNo, String paymentNo, String source, long expireAtMs) {}

    @PostMapping("/payments")
    public List<Created> create(
            @RequestParam long dropId, @RequestParam(required = false) String orderNo) {
        drops.requireInActiveSkin(dropId);
        return orders.payable(dropId, orderNo).stream()
                .map(
                        o -> {
                            var p = payments.create(o.userId(), o.orderNo());
                            return new Created(
                                    o.orderNo(),
                                    p.paymentNo(),
                                    o.source(),
                                    p.expireAt().toInstant(OrderSummary.OFFSET).toEpochMilli());
                        })
                .toList();
    }

    public record OrderWindow(String orderNo, java.time.LocalDateTime createdAt, java.time.LocalDateTime expireAt) {}

    /** Read the actual issue time used by MySQL when verifying fixed-date bench fixtures. */
    @GetMapping("/order-windows")
    public List<OrderWindow> windows(@RequestParam long dropId) {
        drops.requireInActiveSkin(dropId);
        return db.sql("SELECT order_no,created_at,expire_at FROM fd_order WHERE drop_id=? ORDER BY id")
                .param(dropId).query(OrderWindow.class).list();
    }

    @GetMapping("/clock")
    public Map<String, Long> clock() {
        return Map.of("nowMs", orders.now().toInstant(OrderSummary.OFFSET).toEpochMilli());
    }

    @GetMapping("/payment-faults")
    public Map<String, Object> faults(@RequestParam(required = false) Long dropId) {
        return faults.view(dropId);
    }

    @PutMapping("/payment-faults")
    public Map<String, Object> configure(@Valid @RequestBody BenchFaults.Rates rates) {
        channel.reset();
        faults.reset(rates);
        return faults.view(null);
    }

    @GetMapping("/channel")
    public Map<String, Object> ledger(@RequestParam long dropId) {
        return channel.ledger(dropId);
    }
}
