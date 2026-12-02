package com.fairdrop.pickup.application;

import com.fairdrop.common.BizException;
import com.fairdrop.payment.application.OrderLookup;
import com.fairdrop.pickup.domain.Pickups;
import com.fairdrop.pickup.domain.Pickups.*;
import com.fairdrop.pickup.domain.ScanLimit;
import com.fairdrop.store.StoreService;
import com.fairdrop.user.UserService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class PickupService {
    private final Pickups pickups;
    private final OrderLookup orders;
    private final StoreService stores;
    private final UserService users;
    private final ScanLimit limit;

    public PickupService(
            Pickups pickups,
            OrderLookup orders,
            StoreService stores,
            UserService users,
            ScanLimit limit) {
        this.limit = limit;
        this.pickups = pickups;
        this.orders = orders;
        this.stores = stores;
        this.users = users;
    }

    @Transactional
    public Optional<Ticket> current(long user, String order) {
        return pickups.ticket(orders.lockPaidWinner(user, order)).map(Ticket::visible);
    }

    @Transactional
    public Ticket issue(long user, String order, long store) {
        String no = orders.lockPaidWinner(user, order);
        var existing = pickups.ticket(no);
        if (existing.isPresent()) {
            if (existing.get().storeId() != store)
                throw BizException.conflict("PICKUP_BOUND", "订单已绑定其他门店");
            return existing.get().visible();
        }
        requireEnabled(store);
        String code = UUID.randomUUID().toString();
        pickups.issue(no, store, code);
        return new Ticket(no, store, code, "READY");
    }

    @Transactional
    public Receipt scan(long terminal, UUID code, UUID key) {
        if (!limit.allow(terminal)) throw BizException.tooManyRequests("SCAN_LIMIT", "扫码过于频繁", 60);
        long store =
                pickups.terminalStore(terminal)
                        .orElseThrow(
                                () -> BizException.forbidden("TERMINAL_REQUIRED", "账号未绑定门店终端"));
        requireEnabled(store);
        var ticket =
                pickups.lockCode(code.toString(), store)
                        .orElseThrow(() -> BizException.notFound("TICKET_NOT_FOUND", "此门店无该提货码"));
        String no = ticket.orderNo();
        if (!no.equals(pickups.bindRequest(terminal, key.toString(), no))) {
            throw BizException.conflict("REQUEST_KEY_REUSED", "请求编号已用于其他订单");
        }
        if (pickups.consume(no)) pickups.record(no, store, terminal);
        return pickups.receipt(no);
    }

    private void requireEnabled(long store) {
        if (!stores.get(store).enabled()) throw BizException.conflict("STORE_DISABLED", "门店已停用");
    }

    @Transactional
    public void bind(long terminal, long store) {
        if (!users.briefs(List.of(terminal)).containsKey(terminal)) {
            throw BizException.notFound("TERMINAL_USER_NOT_FOUND", "终端账号不存在");
        }
        requireEnabled(store);
        pickups.bind(terminal, store);
    }

    @Transactional
    public void revoke(long terminal) {
        pickups.revoke(terminal);
    }

    public List<Receipt> recent() {
        return pickups.recent();
    }
}
