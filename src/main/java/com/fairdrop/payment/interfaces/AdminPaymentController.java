package com.fairdrop.payment.interfaces;

import com.fairdrop.common.PageResult;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.*;
import com.fairdrop.payment.interfaces.dto.OrderView;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/admin")
public class AdminPaymentController {
    private final OrderQueryService query;
    private final OutboxRelayService relay;

    AdminPaymentController(OrderQueryService query, OutboxRelayService relay) {
        this.query = query;
        this.relay = relay;
    }

    record Pay(String paymentNo, String status, String notifiedAt) {}

    record Detail(
            @JsonUnwrapped OrderView order,
            long userId,
            Integer bucketRank,
            Integer slotNo,
            List<Pay> payments,
            List<PaymentRepository.RefundState> refunds) {}

    record Bucket(
            String bucketKey,
            String skuName,
            int quota,
            int lastRank,
            long nextRank,
            String exhaustedAt,
            String exhaustedReason,
            int released,
            List<BackfillRepository.SlotState> slots) {}

    @GetMapping("/drops/{id}/orders")
    public Map<String, Object> orders(
            @PathVariable long id,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        var result = query.admin(id, status, page, size);
        var details =
                result.page().items().stream()
                        .map(
                                d ->
                                        new Detail(
                                                OrderView.of(d.order()),
                                                d.userId(),
                                                d.bucketRank(),
                                                d.slotNo(),
                                                d.payments().stream()
                                                        .map(
                                                                p ->
                                                                        new Pay(
                                                                                p.paymentNo(),
                                                                                p.status(),
                                                                                OrderView.time(
                                                                                        p
                                                                                                .notifiedAt())))
                                                        .toList(),
                                                d.refunds()))
                        .toList();
        return Map.of(
                "counts",
                result.counts(),
                "refunds",
                result.refunds(),
                "page",
                new PageResult<>(details, result.page().total(), page, size));
    }

    @GetMapping("/drops/{id}/backfill")
    public Map<String, Object> backfill(@PathVariable long id) {
        var result = query.backfill(id);
        var buckets =
                result.buckets().stream()
                        .map(
                                b -> {
                                    var c = b.cursor();
                                    return new Bucket(
                                            c.bucketKey(),
                                            b.skuName(),
                                            c.quota(),
                                            c.lastRank(),
                                            c.nextRank(),
                                            OrderView.time(c.exhaustedAt()),
                                            c.exhaustedReason(),
                                            b.released(),
                                            b.slots());
                                })
                        .toList();
        return Map.of(
                "issuedAt",
                OrderView.time(result.issue().issuedAt()),
                "backfillDeadline",
                OrderView.time(result.issue().backfillDeadline()),
                "deadLetters",
                result.deadLetters(),
                "buckets",
                buckets);
    }

    @PostMapping("/outbox/{id}/replay")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void replay(@PathVariable long id) {
        relay.replay(id);
    }
}
