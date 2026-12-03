package com.fairdrop.payment.interfaces;

import com.fairdrop.auth.UserContext;
import com.fairdrop.common.PageResult;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.interfaces.dto.OrderView;

import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private final OrderLookup lookup;
    private final OrderQueryService query;
    private final ForfeitService closing;

    public OrderController(
            OrderLookup lookup,
            OrderQueryService query,
            ForfeitService closing) {
        this.lookup = lookup;
        this.query = query;
        this.closing = closing;
    }

    record PendingView(
            String orderNo,
            long dropId,
            String dropTitle,
            long skuId,
            String skuName,
            String status,
            String acceptedAt) {}

    @GetMapping("/me")
    public Map<String, Object> list(
            @RequestParam(required = false) Long dropId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        var result = query.myPage(UserContext.require().id(), dropId, page, size);
        var pending =
                result.pending().stream()
                        .map(
                                v ->
                                        new PendingView(
                                                v.order().orderNo(),
                                                v.order().dropId(),
                                                v.dropTitle(),
                                                v.order().skuId(),
                                                v.skuName(),
                                                "CREATING",
                                                OrderView.time(v.order().acceptedAt())))
                        .toList();
        var data = result.page();
        return Map.of(
                "pending",
                pending,
                "page",
                new PageResult<>(
                        data.items().stream().map(OrderView::of).toList(),
                        data.total(),
                        page,
                        size));
    }

    @GetMapping("/{orderNo}")
    public OrderView detail(@PathVariable String orderNo) {
        return OrderView.of(lookup.myOrder(UserContext.require().id(), orderNo));
    }

    @PostMapping("/{orderNo}/forfeit")
    public OrderView forfeit(@PathVariable String orderNo) {
        return OrderView.of(closing.forfeit(UserContext.require().id(), orderNo));
    }
}
