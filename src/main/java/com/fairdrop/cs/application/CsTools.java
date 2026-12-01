package com.fairdrop.cs.application;

import com.fairdrop.common.*;
import com.fairdrop.cs.domain.*;
import com.fairdrop.draw.MyDrawQuery;
import com.fairdrop.drop.*;
import com.fairdrop.fcfs.application.SaleViews;
import com.fairdrop.payment.application.*;
import com.fairdrop.registration.*;
import com.fairdrop.store.StoreService;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

@Service
public class CsTools {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CsTools.class);
    public static final Map<String, String> LABELS =
            Map.of(
                    "list_drops",
                    "查公开发售",
                    "get_drop_rules",
                    "查发售规则",
                    "get_fcfs_status",
                    "查先到先得场次和款式库存",
                    "get_my_registration",
                    "查你的登记",
                    "list_my_registrations",
                    "查你的登记记录",
                    "get_my_draw",
                    "查你的抽签结果",
                    "get_my_orders",
                    "查你的订单",
                    "request_forfeit",
                    "生成放弃确认单");
    private final CsRepository repo;
    private final CsActionService actions;
    private final DropQueryService drops;
    private final StoreService stores;
    private final SaleViews sales;
    private final MyDrawQuery draws;
    private final RegistrationService registration;
    private final MyRegistrationListService history;
    private final OrderLookup orders;
    private final CsTurnService turns;

    public CsTools(
            CsRepository repo,
            CsActionService actions,
            DropQueryService drops,
            StoreService stores,
            SaleViews sales,
            MyDrawQuery draws,
            RegistrationService registration,
            MyRegistrationListService history,
            OrderLookup orders,
            CsTurnService turns) {
        this.repo = repo;
        this.actions = actions;
        this.drops = drops;
        this.stores = stores;
        this.sales = sales;
        this.draws = draws;
        this.registration = registration;
        this.history = history;
        this.orders = orders;
        this.turns = turns;
    }

    public Object call(String hash, String name, Map<String, Object> args) {
        CsSession s = repo.byToken(hash).orElseThrow(() -> BizException.unauthorized("会话令牌已失效"));
        String tool = LABELS.containsKey(name) ? name : "unknown";
        long started = System.nanoTime();
        String result = "OK";
        try {
            if (!s.turnState().equals("RUNNING")) {
                LOG.error("空闲客服会话收到工具调用 session={} tool={}", s.sessionNo(), tool);
                throw BizException.conflict("CS_NO_RUNNING_TURN", "当前没有提问");
            }
            String parameter = parameter(name);
            if (!args.keySet().equals(parameter == null ? Set.of() : Set.of(parameter)))
                throw invalid();
            long dropId = 0;
            if ("dropId".equals(parameter)) {
                if (!(args.get("dropId") instanceof Integer || args.get("dropId") instanceof Long))
                    throw invalid();
                dropId = ((Number) args.get("dropId")).longValue();
                if (dropId <= 0) throw invalid();
            }
            return switch (name) {
                case "list_drops" -> listDrops();
                case "get_drop_rules" -> rules(dropId);
                case "get_fcfs_status" -> sales.visible(dropId);
                case "get_my_registration" -> registration(s.userId(), dropId);
                case "list_my_registrations" -> registrations(s.userId());
                case "get_my_draw" -> draw(s.userId(), dropId);
                case "get_my_orders" ->
                        orders.myOrders(s.userId()).stream().map(CsTools::order).toList();
                case "request_forfeit" -> requestForfeit(s, args.get("orderNo"));
                default -> throw invalid();
            };
        } catch (RuntimeException failure) {
            result = failure instanceof BizException business ? business.code() : "QUERY_ERROR";
            throw failure;
        } finally {
            LOG.info(
                    "客服工具 session={} turn={} tool={} result={} elapsedMs={}",
                    s.sessionNo(),
                    s.turns(),
                    tool,
                    result,
                    (System.nanoTime() - started) / 1_000_000);
        }
    }

    private Object listDrops() {
        return drops.listVisible().stream()
                .map(
                        d ->
                                Map.of(
                                        "dropId",
                                        d.id(),
                                        "title",
                                        d.title(),
                                        "status",
                                        d.status(),
                                        "phase",
                                        d.phase(),
                                        "opensAt",
                                        time(d.opensAt()),
                                        "closesAt",
                                        time(d.closesAt()),
                                        "drawAt",
                                        time(d.drawAt())))
                .toList();
    }

    private Object rules(long id) {
        var d = drops.viewVisible(id);
        return Map.of(
                "title",
                d.title(),
                "opensAt",
                time(d.opensAt()),
                "closesAt",
                time(d.closesAt()),
                "drawAt",
                time(d.drawAt()),
                "paymentWindowMinutes",
                d.paymentWindowMinutes(),
                "skus",
                d.skus().stream()
                        .map(
                                x ->
                                        Map.of(
                                                "skuId",
                                                x.id(),
                                                "name",
                                                x.name(),
                                                "totalQuota",
                                                x.totalQuota()))
                        .toList(),
                "stores",
                stores.listEnabled().stream()
                        .map(
                                x ->
                                        Map.of(
                                                "name",
                                                x.name(),
                                                "address",
                                                x.address(),
                                                "opensAt",
                                                x.openTime(),
                                                "closesAt",
                                                x.closeTime()))
                        .toList(),
                "rules",
                "一人一次，按款式分开抽，公开可验证，没中自动候补");
    }

    private record RegistrationView(
            long dropId, Object status, Long skuId, OffsetDateTime acceptedAt, boolean verifying) {}

    private Object registration(long user, long drop) {
        var r = registration.findMine(user, drop);
        return new RegistrationView(
                drop, r.status(), r.skuId(), time(r.acceptedAt()), r.verifying());
    }

    private record HistoryView(
            long dropId,
            String dropTitle,
            long skuId,
            String skuName,
            OffsetDateTime acceptedAt,
            Object drawResult) {}

    private Object registrations(long user) {
        return history.list(user, 1, 20).items().stream()
                .map(
                        r ->
                                new HistoryView(
                                        r.dropId(),
                                        r.dropTitle(),
                                        r.skuId(),
                                        r.skuName(),
                                        time(r.acceptedAt()),
                                        r.drawResult()))
                .toList();
    }

    private record DrawView(
            String drawStatus,
            String entry,
            Long skuId,
            String skuName,
            MyDrawQuery.DrawResult drawResult,
            String reason,
            List<OrderView> orders) {}

    private Object draw(long user, long id) {
        var draw = draws.find(user, id);
        var result = draw.drawResult();
        var related =
                result != null && "WAITLIST".equals(result.outcome())
                        ? orders.myOrders(user).stream()
                                .filter(o -> o.dropId() == id)
                                .map(CsTools::order)
                                .toList()
                        : List.<OrderView>of();
        String reason =
                result == null || result.reasonCode() == null
                        ? null
                        : switch (result.reasonCode()) {
                            case "MULTI_ACCOUNT" -> "多账号";
                            case "RATE_ABUSE" -> "异常频繁请求";
                            case "MANUAL" -> "人工审核";
                            case "SCALPER_LEAD" -> "关联到黄牛帖、经人工复核";
                            default -> "请转人工核对";
                        };
        return new DrawView(
                draw.drawStatus(),
                draw.entry(),
                draw.skuId(),
                draw.skuName(),
                result,
                reason,
                related);
    }

    private Object requestForfeit(CsSession s, Object orderNo) {
        if (!(orderNo instanceof String no) || !no.matches("FD[a-z2-7]{16}")) throw invalid();
        var card = actions.request(s, no);
        turns.confirm(s, card);
        return Map.of("action", card, "message", "请在对话里的卡片上确认");
    }

    public static String parameter(String name) {
        return switch (name) {
            case "get_drop_rules", "get_my_draw", "get_my_registration", "get_fcfs_status" ->
                    "dropId";
            case "request_forfeit" -> "orderNo";
            default -> null;
        };
    }

    private static OffsetDateTime time(LocalDateTime t) {
        return t == null ? null : t.atOffset(ZoneOffset.ofHours(8));
    }

    private static BizException invalid() {
        return BizException.badRequest("INVALID_REQUEST", "工具参数无效");
    }

    private record OrderView(
            String orderNo,
            String dropTitle,
            String skuName,
            String source,
            int amountCents,
            String status,
            Object expireAt,
            String closeReason) {}

    private static OrderView order(OrderSummary o) {
        return new OrderView(
                o.orderNo(),
                o.dropTitle(),
                o.skuName(),
                o.source(),
                o.amountCents(),
                o.status().name(),
                time(o.expireAt()),
                o.closeReason());
    }
}
