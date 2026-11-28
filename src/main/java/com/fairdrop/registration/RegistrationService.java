package com.fairdrop.registration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.common.BizException;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.registration.broker.BrokerConfirmPublisher;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.Registrant;
import com.fairdrop.skin.SkinRegistry;
import com.fairdrop.user.User;
import com.fairdrop.user.UserService;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 登记链路 v1。
 *
 * <pre>
 * 请求线程：发售可见？ → 款式属于这场发售？ → 外壳资格规则 → register.lua（Redis 时钟判窗口 + BitMap 去重）
 *   ├─ 不在窗口内          → 409
 *   ├─ 新登记              → BROKER_CONFIRM：发消息，异步等确认；REDIS_STREAM：脚本里已经 XADD，直接成功
 *   └─ 去重位已存在        → BROKER_CONFIRM：先查库，有就「已登记」，没有就重发一次再等确认
 *                            REDIS_STREAM：直接「已登记」（对照组保持原版做法）
 * 确认回调线程：确认成功 → 200 登记成功；nack / 被退回 / 超时 / 发不出去 → 202 处理中
 * </pre>
 *
 * 资格规则在 Lua 之前判：不合格的人不会占到去重位。截止判断只在 Lua 里用 Redis 时钟做，这里不用本机时钟。
 *
 * <p>为什么「去重位已存在」不能直接回「已登记」：去重位是在确认之前写的。确认失败（broker 断开、消息被退回、
 * 超时）之后，去重位还在、消息却没进队列。如果重试时直接回「已登记」，这个用户就再也进不了名单。
 * 重发是安全的：同一个人的重复消息到了数据库，会被 (drop_id, user_id) 唯一索引拦下。
 *
 * <p>这一版每次登记要查三次主键（发售、款式、用户），都是读；写库的洪峰交给消息队列削平。
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final DropQueryService dropQueryService;
    private final DropSkuMapper skuMapper;
    private final UserService userService;
    private final SkinRegistry skins;
    private final RegistrationGate gate;
    private final RegistrationMapper registrationMapper;
    private final BrokerConfirmPublisher publisher;
    private final AckMode ackMode;

    public RegistrationService(DropQueryService dropQueryService, DropSkuMapper skuMapper, UserService userService,
                               SkinRegistry skins, RegistrationGate gate, RegistrationMapper registrationMapper,
                               BrokerConfirmPublisher publisher, RegistrationProperties properties) {
        this.dropQueryService = dropQueryService;
        this.skuMapper = skuMapper;
        this.userService = userService;
        this.skins = skins;
        this.gate = gate;
        this.registrationMapper = registrationMapper;
        this.publisher = publisher;
        this.ackMode = properties.ackMode();
    }

    /**
     * @param status     REGISTERED / ALREADY_REGISTERED 对应 HTTP 200，PROCESSING 对应 202
     * @param acceptedAt 受理时间（Redis 时钟）；已登记时是库里记录的受理时间
     */
    public record Outcome(RegistrationStatus status, long dropId, long skuId, LocalDateTime acceptedAt) {
    }

    /**
     * 登记。校验不过直接抛 {@link BizException}（在请求线程上）；受理之后返回的 future 只会正常完成。
     *
     * @param userId 调用方在请求线程上从 UserContext 取出来传进来：确认回调在别的线程上，那里没有登录态
     */
    public CompletableFuture<Outcome> register(long userId, long dropId, long skuId) {
        Drop drop = dropQueryService.requireVisible(dropId);
        requireSkuOf(drop, skuId);
        User user = userService.require(userId);
        EligibilityResult eligibility = skins.eligibility()
                .check(new Registrant(user.getId(), user.realNameVerified()), drop);
        if (!eligibility.eligible()) {
            throw BizException.forbidden(eligibility.reasonCode(), eligibility.message());
        }

        RegistrationGate.Result gateResult = gate.tryAccept(drop, userId, skuId, ackMode);
        LocalDateTime acceptedAt = gate.toBusinessTime(gateResult.redisTimeMillis());
        return switch (gateResult.verdict()) {
            case NOT_OPEN -> throw BizException.conflict("REGISTRATION_NOT_OPEN", "登记还没开始");
            case CLOSED -> throw BizException.conflict("REGISTRATION_CLOSED", "登记已截止");
            case NEW -> ackMode == AckMode.REDIS_STREAM
                    ? done(RegistrationStatus.REGISTERED, dropId, skuId, acceptedAt)
                    : publishAndAwait(userId, dropId, skuId, gateResult.redisTimeMillis(), false);
            case EXISTS -> onAlreadyMarked(userId, dropId, skuId, gateResult.redisTimeMillis());
            case WINDOW_MISSING -> throw new IllegalStateException("tryAccept 不会返回 WINDOW_MISSING");
        };
    }

    private CompletableFuture<Outcome> onAlreadyMarked(long userId, long dropId, long skuId, long nowMillis) {
        if (ackMode == AckMode.REDIS_STREAM) {
            // 对照组：去重位和 XADD 在同一个脚本里原子写入，「有位没消息」只会在切主丢数据时出现，而那时位也丢了
            return done(RegistrationStatus.ALREADY_REGISTERED, dropId, skuId, gate.toBusinessTime(nowMillis));
        }
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return done(RegistrationStatus.ALREADY_REGISTERED, dropId, existing.getSkuId(), existing.getAcceptedAt());
        }
        // 有去重位、库里没有：可能还在队列里，也可能上次确认失败、消息根本没进队列。重发一次，等确认
        return publishAndAwait(userId, dropId, skuId, nowMillis, true);
    }

    private CompletableFuture<Outcome> publishAndAwait(long userId, long dropId, long skuId, long acceptedAtMs,
                                                       boolean republish) {
        LocalDateTime acceptedAt = gate.toBusinessTime(acceptedAtMs);
        return publisher.publish(RegistrationMessage.create(dropId, userId, skuId, acceptedAtMs))
                .thenApply(result -> {
                    if (result.confirmed()) {
                        return new Outcome(RegistrationStatus.REGISTERED, dropId, skuId, acceptedAt);
                    }
                    log.warn("登记{}未得到 broker 确认，返回 202：dropId={} userId={} 原因={}",
                            republish ? "重发" : "", dropId, userId, result.failure());
                    return new Outcome(RegistrationStatus.PROCESSING, dropId, skuId, acceptedAt);
                });
    }

    private static CompletableFuture<Outcome> done(RegistrationStatus status, long dropId, long skuId,
                                                   LocalDateTime acceptedAt) {
        return CompletableFuture.completedFuture(new Outcome(status, dropId, skuId, acceptedAt));
    }

    private void requireSkuOf(Drop drop, long skuId) {
        boolean belongs = skuMapper.exists(new LambdaQueryWrapper<DropSku>()
                .eq(DropSku::getId, skuId)
                .eq(DropSku::getDropId, drop.getId()));
        if (!belongs) {
            throw BizException.badRequest("SKU_NOT_IN_DROP", "款式不属于这场发售");
        }
    }

    /** 我在这场发售里的登记。以数据库为准；库里没有、去重位有，说明已受理还没落库（或者确认失败过）。 */
    public MyRegistration findMine(long userId, long dropId) {
        dropQueryService.requireVisible(dropId);
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return new MyRegistration(dropId, RegistrationStatus.REGISTERED, existing.getSkuId(),
                    existing.getAcceptedAt(), "已登记");
        }
        if (gate.isMarked(dropId, userId)) {
            return new MyRegistration(dropId, RegistrationStatus.PROCESSING, null, null,
                    "已受理，正在写入名单，请稍后再查；登记截止前一直没有变成已登记的话，请重新提交登记");
        }
        return new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null, "还没有登记");
    }

    public record MyRegistration(long dropId, RegistrationStatus status, Long skuId, LocalDateTime acceptedAt,
                                 String message) {
    }
}
