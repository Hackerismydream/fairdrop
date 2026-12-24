package com.fairdrop.cs.application;

import com.fairdrop.common.*;
import com.fairdrop.cs.domain.*;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.OrderStatus;

import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class CsActionService {
    private final CsRepository repo;
    private final CsProperties config;
    private final OrderLookup orders;
    private final ForfeitService forfeit;
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    public CsActionService(
            CsRepository repo, CsProperties config, OrderLookup orders, ForfeitService forfeit) {
        this.repo = repo;
        this.config = config;
        this.orders = orders;
        this.forfeit = forfeit;
    }

    public record Card(
            String actionNo,
            String kind,
            String status,
            int turnNo,
            String orderNo,
            String dropTitle,
            String skuName,
            Integer amountCents,
            OffsetDateTime orderExpireAt,
            String closeReason,
            OffsetDateTime expiresAt,
            String errorCode) {}

    public Card request(CsSession s, String orderNo) {
        var order = orders.myOrder(s.userId(), orderNo);
        if (order.status() != OrderStatus.PENDING_PAYMENT)
            throw BizException.conflict("ORDER_NOT_PENDING", "订单当前状态为 " + order.status());
        return card(repo.request(s, orderNo, CsIds.number("CA"), config.actionTtl()), order);
    }

    private CsAction mine(long user, String no) {
        return repo.action(no)
                .filter(a -> a.userId() == user)
                .orElseThrow(() -> BizException.notFound("CS_ACTION_NOT_FOUND", "没有找到确认单"));
    }

    public Card cancel(long user, String no) {
        mine(user, no);
        repo.update(no, "PENDING", "CANCELLED", null);
        return view(mine(user, no));
    }

    public Card confirm(long user, String no) {
        CsAction a = mine(user, no);
        if (!active.add(no)) throw BizException.conflict("CS_ACTION_IN_PROGRESS", "确认单处理中");
        try {
            if (!repo.claimAction(a)) {
                repo.expire(no);
                a = mine(user, no);
                a.requireRepeatable();
                return view(a);
            }
            try {
                forfeit.forfeit(user, a.orderNo());
            } catch (BizException e) {
                if (Set.of("ORDER_ALREADY_PAID", "ORDER_NOT_FOUND").contains(e.code())) {
                    if (!repo.update(no, "CONFIRMING", "FAILED", e.code()))
                        return view(mine(user, no));
                } else if ("SERVICE_BUSY".equals(e.code()))
                    repo.update(no, "CONFIRMING", "PENDING", null);
                throw e;
            } catch (RuntimeException e) {
                if (DependencyFailures.classify(e).isPresent()) {
                    repo.update(no, "CONFIRMING", "PENDING", null);
                    throw BizException.serviceBusy();
                }
                throw e;
            }
            repo.update(no, "CONFIRMING", "DONE", null);
            return view(mine(user, no));
        } finally {
            active.remove(no);
        }
    }

    public void compensate() {
        repo.expire();
        for (var a : repo.stuckActions()) {
            if (!active.add(a.actionNo())) continue;
            try {
                var state = orders.myOrder(a.userId(), a.orderNo()).status();
                String next =
                        switch (state) {
                            case CLOSED -> "DONE";
                            case PAID -> "FAILED";
                            default -> repo.now().isBefore(a.expiresAt()) ? "PENDING" : "EXPIRED";
                        };
                repo.update(
                        a.actionNo(),
                        "CONFIRMING",
                        next,
                        state == OrderStatus.PAID ? "ORDER_ALREADY_PAID" : null);
            } catch (BizException e) {
                if ("ORDER_NOT_FOUND".equals(e.code()))
                    repo.update(a.actionNo(), "CONFIRMING", "FAILED", e.code());
                else throw e;
            } finally {
                active.remove(a.actionNo());
            }
        }
    }

    public Card view(CsAction a) {
        if ("ORDER_NOT_FOUND".equals(a.errorCode())) return card(a, null);
        return card(a, orders.myOrder(a.userId(), a.orderNo()));
    }

    private Card card(CsAction a, OrderSummary o) {
        return new Card(
                a.actionNo(),
                a.kind(),
                a.status(),
                a.turnNo(),
                a.orderNo(),
                o == null ? null : o.dropTitle(),
                o == null ? null : o.skuName(),
                o == null ? null : o.amountCents(),
                o == null ? null : o.expireAt().atOffset(OrderSummary.OFFSET),
                o == null ? null : o.closeReason(),
                a.expiresAt().atOffset(OrderSummary.OFFSET),
                a.errorCode());
    }
}
