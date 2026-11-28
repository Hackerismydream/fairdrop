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
 * 请求线程：发售可见？ → 款式属于这场发售？ → 外壳资格规则 → register.lua（Redis 时钟判窗口 + BitMap 去重 + 记首次受理）
 *   ├─ 不在窗口内          → 409
 *   ├─ 新登记              → BROKER_CONFIRM：发消息，异步等确认；REDIS_STREAM：脚本里已经 XADD，直接成功
 *   ├─ 去重位已存在、换了款式 → 409（款式在首次受理时就定了）
 *   └─ 去重位已存在、款式一样 → BROKER_CONFIRM：先查库，有就「已登记」；没有、又抢到了重发冷却，就按首次受理的
 *                            款式和时间重发，再等确认；冷却期内不重发，直接 202
 *                            REDIS_STREAM：直接「已登记」（对照组保持原版做法，不查库）
 * 发送线程池：建连、发消息；确认回调线程：确认成功 → 200 登记成功；nack / 被退回 / 超时 / 发不出去 → 202 处理中
 * 确认的截止时刻 = 这次 register.lua 返回 + confirm-timeout，排队、建连、等确认都算在里面
 * </pre>
 *
 * 资格规则在 Lua 之前判：不合格的人不会占到去重位。截止判断只在 Lua 里用 Redis 时钟做，这里不用本机时钟。
 *
 * <p>为什么「去重位已存在」不能直接回「已登记」：去重位是在确认之前写的。确认失败（broker 断开、消息被退回、
 * 超时）之后，去重位还在、消息却没进队列。如果重试时直接回「已登记」，这个用户就再也进不了名单。
 * 重发是安全的：同一个人的重复消息到了数据库，会被 (drop_id, user_id) 唯一索引拦下。
 *
 * <p>为什么重发要用首次受理的款式和时间：唯一索引留下的是先落库的那条。上一条可能还在队列里排着，
 * 重发如果带这次请求的款式，确认之后告诉用户的款式就可能不是名单里的款式。所以首次受理时在同一个脚本里
 * 把款式和时间记下来，重发、回显都用它；这次请求换了款式，一律 409，不说成功。
 *
 * <p>为什么重发要冷却：队列有积压时，库里没行的时间会拉长。不限的话，这段时间里同一个人每提交一次就多一条
 * 持久化消息，正好在最需要削峰的时候放大写入。冷却和 confirm-timeout 一样长（新登记时就开始算），
 * 冷却期内上一条要么还在等确认，要么已经在队列里，再发一条没有用；冷却期过了还没落库，才值得重发。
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
    private final long confirmTimeoutNanos;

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
        this.confirmTimeoutNanos = properties.confirmTimeout().toNanos();
    }

    /**
     * @param status     REGISTERED / ALREADY_REGISTERED 对应 HTTP 200，PROCESSING 对应 202
     * @param skuId      登记的款式：首次受理时的款式；已登记时是库里的
     * @param acceptedAt 受理时间（Redis 时钟）：首次受理时的时间；已登记时是库里的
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

        RegistrationGate.Result accepted = gate.tryAccept(drop, userId, skuId, ackMode);
        return switch (accepted.verdict()) {
            case NOT_OPEN -> throw BizException.conflict("REGISTRATION_NOT_OPEN", "登记还没开始");
            case CLOSED -> throw BizException.conflict("REGISTRATION_CLOSED", "登记已截止");
            case SKU_LOCKED -> throw skuLocked(accepted.firstSkuId());
            case NEW -> ackMode == AckMode.REDIS_STREAM
                    ? done(RegistrationStatus.REGISTERED, dropId, accepted)
                    : publishAndAwait(userId, dropId, accepted, false);
            case EXISTS -> onAlreadyMarked(userId, dropId, accepted);
            case WINDOW_MISSING -> throw new IllegalStateException("tryAccept 不会返回 WINDOW_MISSING");
        };
    }

    /** 款式在首次受理时就定了。库里有没有行都是这个规则：换款式一律 409，不说成功。 */
    private static BizException skuLocked(long firstSkuId) {
        return BizException.conflict("REGISTRATION_SKU_LOCKED",
                "你在这场发售已经选了款式 " + firstSkuId + "，登记后不能更换；登记状态请查看「我的登记」");
    }

    private CompletableFuture<Outcome> onAlreadyMarked(long userId, long dropId, RegistrationGate.Result accepted) {
        if (ackMode == AckMode.REDIS_STREAM) {
            // 对照组：去重位和 XADD 在同一个脚本里原子写入，「有位没消息」只会在切主丢数据时出现，而那时位也丢了。
            // 回显的款式和时间用首次受理记下的，不用这次请求的
            return done(RegistrationStatus.ALREADY_REGISTERED, dropId, accepted);
        }
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return CompletableFuture.completedFuture(new Outcome(RegistrationStatus.ALREADY_REGISTERED, dropId,
                    existing.getSkuId(), existing.getAcceptedAt()));
        }
        if (!accepted.publishPermit()) {
            // 冷却期内：上一条可能还在等确认，也可能已经在队列里排着，不再加一条
            return done(RegistrationStatus.PROCESSING, dropId, accepted);
        }
        // 有去重位、库里没有：可能还在队列里，也可能上次确认失败、消息根本没进队列。按首次受理的内容重发一次，等确认
        return publishAndAwait(userId, dropId, accepted, true);
    }

    /**
     * 发的永远是首次受理的款式和时间：新登记时它们就是这一次的，重发时是第一次的。
     * 截止时刻却按这一次算（这次脚本返回 + confirm-timeout）：首次受理可能是几分钟前，按它算的话重发永远超时。
     */
    private CompletableFuture<Outcome> publishAndAwait(long userId, long dropId, RegistrationGate.Result accepted,
                                                       boolean republish) {
        long skuId = accepted.firstSkuId();
        LocalDateTime acceptedAt = gate.toBusinessTime(accepted.firstAcceptedAtMs());
        long deadlineNanos = accepted.answeredAtNanos() + confirmTimeoutNanos;
        return publisher.publish(RegistrationMessage.create(dropId, userId, skuId, accepted.firstAcceptedAtMs()),
                        deadlineNanos)
                .thenApply(result -> {
                    if (result.confirmed()) {
                        return new Outcome(RegistrationStatus.REGISTERED, dropId, skuId, acceptedAt);
                    }
                    log.warn("登记{}未得到 broker 确认，返回 202：dropId={} userId={} 原因={}",
                            republish ? "重发" : "", dropId, userId, result.failure());
                    return new Outcome(RegistrationStatus.PROCESSING, dropId, skuId, acceptedAt);
                });
    }

    private CompletableFuture<Outcome> done(RegistrationStatus status, long dropId, RegistrationGate.Result accepted) {
        return CompletableFuture.completedFuture(new Outcome(status, dropId, accepted.firstSkuId(),
                gate.toBusinessTime(accepted.firstAcceptedAtMs())));
    }

    private void requireSkuOf(Drop drop, long skuId) {
        boolean belongs = skuMapper.exists(new LambdaQueryWrapper<DropSku>()
                .eq(DropSku::getId, skuId)
                .eq(DropSku::getDropId, drop.getId()));
        if (!belongs) {
            throw BizException.badRequest("SKU_NOT_IN_DROP", "款式不属于这场发售");
        }
    }

    /**
     * 我在这场发售里的登记。以数据库为准；库里没有、去重位有，说明已受理还没落库（或者确认失败过），
     * 这时款式和受理时间取首次受理记录。
     */
    public MyRegistration findMine(long userId, long dropId) {
        dropQueryService.requireVisible(dropId);
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return new MyRegistration(dropId, RegistrationStatus.REGISTERED, existing.getSkuId(),
                    existing.getAcceptedAt(), "已登记");
        }
        if (gate.isMarked(dropId, userId)) {
            RegistrationGate.FirstAccept first = gate.firstAccept(dropId, userId);
            return new MyRegistration(dropId, RegistrationStatus.PROCESSING,
                    first == null ? null : first.skuId(),
                    first == null ? null : gate.toBusinessTime(first.acceptedAtMs()),
                    "已受理，正在写入名单，请稍后再查；登记截止前一直没有变成已登记的话，请按原来的款式重新提交登记");
        }
        return new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null, "还没有登记");
    }

    public record MyRegistration(long dropId, RegistrationStatus status, Long skuId, LocalDateTime acceptedAt,
                                 String message) {
    }
}
