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
 *
 * 核对模式（BROKER_CONFIRM，Redis 切过主或重启过，见 register.lua）：
 *   ├─ 新登记               → 照常发消息，确认了也只回 202，不回显款式（不查库）
 *   └─ 去重位已存在（两种）  → 先查库：有行 → 款式和行一样 200 已登记（库里的款式和时间），不一样 409 点名库里的款式
 *                               没行 → 换了款式 409，不点名；款式一样照常重发（冷却期内不发），确认了也只回 202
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
 * <p>为什么要有核对模式：200 回显的款式取自 Redis 的首次受理记录，库里留下的是先落库的那条消息。平时同一个人的
 * 每条消息都带首次受理的款式，两边一定一样。切主丢了这个人的去重位和首次受理记录（复制延迟里还没传到从节点），
 * 而他的第一条消息还在队列里排着：他换个款式再提交，新主把这次当成新登记，确认后回 200 和新款式，
 * 落库的却是排在前面的旧款式。新主自己分不清「真的新」和「丢了」，所以换了进程之后，Redis 说的「新登记」和
 * 首次受理记录都不拿来回答成功，只认库里的行；库里没有就回 202，让用户看「我的登记」。
 * 等切主前发出的消息都落了库（静置期过了、队列排空），按库重建去重位和首次受理记录，再退出核对模式，
 * 见 {@link RegistrationVerifyRecovery}。
 *
 * <p>每次登记要查三次库（发售、这场发售的款式、用户），都是读；写库的洪峰交给消息队列削平。
 * 核对模式下，去重位已存在的提交再多查一次登记表的主键；新登记不多查。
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
     * @param skuId      登记的款式：首次受理时的款式；已登记时是库里的。核对模式下的 202 是 null：
     *                   库里还没有行，Redis 里记的款式不一定是最终落库的那个，不回显
     * @param acceptedAt 受理时间（Redis 时钟）：首次受理时的时间；已登记时是库里的。skuId 是 null 时它也是 null
     */
    public record Outcome(RegistrationStatus status, long dropId, Long skuId, LocalDateTime acceptedAt) {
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
        if (accepted.verify()) {
            return whileVerifying(userId, dropId, skuId, accepted);
        }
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

    /**
     * 核对模式下的回答（只有 BROKER_CONFIRM；NOT_OPEN / CLOSED 不会走到这里）。能说成功的只有库里的行：
     * 一行写进去就不会再变（唯一索引，重复的不更新），它就是最终款式。
     *
     * <p>新登记不查库：可能真是新的，也可能是切主丢了位，但两种都只回 202，查到了也只是把丢了位的那一小部分人的
     * 第一次回答从 202 换成 409 或「已登记」，却要让核对期间每个新来的人多查一次库（演练里切主后的洪峰全是新登记）。
     * 他们再提交一次就走到下面查库的分支，拿到按库的回答。
     */
    private CompletableFuture<Outcome> whileVerifying(long userId, long dropId, long skuId,
                                                      RegistrationGate.Result accepted) {
        if (accepted.verdict() == RegistrationGate.Verdict.NEW) {
            return publishAndAwait(userId, dropId, accepted, false);
        }
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            if (existing.getSkuId() != skuId) {
                throw skuLocked(existing.getSkuId());
            }
            return CompletableFuture.completedFuture(new Outcome(RegistrationStatus.ALREADY_REGISTERED, dropId,
                    existing.getSkuId(), existing.getAcceptedAt()));
        }
        return switch (accepted.verdict()) {
            // Redis 记的首次款式可能是切主之后才记的，排在队列前面的那条才是最终的，不点名
            case SKU_LOCKED -> throw BizException.conflict("REGISTRATION_SKU_LOCKED",
                    "你在这场发售已经提交过登记，登记后不能更换款式；最终款式以「我的登记」为准");
            case EXISTS -> accepted.publishPermit()
                    ? publishAndAwait(userId, dropId, accepted, true)
                    : unconfirmed(dropId);
            default -> throw new IllegalStateException("核对模式不会有这个受理结果: " + accepted.verdict());
        };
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
     * 核对模式下确认了也只回 202、不回显款式：同一个人可能还有一条切主前的消息排在前面。
     */
    private CompletableFuture<Outcome> publishAndAwait(long userId, long dropId, RegistrationGate.Result accepted,
                                                       boolean republish) {
        long skuId = accepted.firstSkuId();
        LocalDateTime acceptedAt = gate.toBusinessTime(accepted.firstAcceptedAtMs());
        long deadlineNanos = accepted.answeredAtNanos() + confirmTimeoutNanos;
        return publisher.publish(RegistrationMessage.create(dropId, userId, skuId, accepted.firstAcceptedAtMs()),
                        deadlineNanos)
                .thenApply(result -> {
                    if (!result.confirmed()) {
                        log.warn("登记{}未得到 broker 确认，返回 202：dropId={} userId={} 原因={}",
                                republish ? "重发" : "", dropId, userId, result.failure());
                    }
                    if (accepted.verify()) {
                        return new Outcome(RegistrationStatus.PROCESSING, dropId, null, null);
                    }
                    return new Outcome(result.confirmed() ? RegistrationStatus.REGISTERED : RegistrationStatus.PROCESSING,
                            dropId, skuId, acceptedAt);
                });
    }

    /** 核对模式下的 202：不回显款式和时间。 */
    private static CompletableFuture<Outcome> unconfirmed(long dropId) {
        return CompletableFuture.completedFuture(new Outcome(RegistrationStatus.PROCESSING, dropId, null, null));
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
     * 这时款式和受理时间取首次受理记录。核对模式下首次受理记录不一定是最终的，不回显；
     * 去重位没有也不说死「没登记」：切主可能把它丢了，第一条消息还在队列里。
     * verifying 告诉前端这场发售正在核对，PROCESSING 和 NOT_REGISTERED 要换一种说法；库里有行时它总是 false：
     * 那一行就是最终结果，核对不核对都一样。
     */
    public MyRegistration findMine(long userId, long dropId) {
        dropQueryService.requireVisible(dropId);
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return new MyRegistration(dropId, RegistrationStatus.REGISTERED, existing.getSkuId(),
                    existing.getAcceptedAt(), "已登记", false);
        }
        boolean verifying = ackMode == AckMode.BROKER_CONFIRM && gate.isVerifying(dropId);
        boolean marked = gate.isMarked(dropId, userId);
        if (verifying) {
            return marked
                    ? new MyRegistration(dropId, RegistrationStatus.PROCESSING, null, null,
                            "已受理，正在核对，最终款式以写入名单的为准，请稍后再查", true)
                    : new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null,
                            "名单里还没有你的登记；系统正在核对，刚提交过的请稍后再查", true);
        }
        if (marked) {
            RegistrationGate.FirstAccept first = gate.firstAccept(dropId, userId);
            return new MyRegistration(dropId, RegistrationStatus.PROCESSING,
                    first == null ? null : first.skuId(),
                    first == null ? null : gate.toBusinessTime(first.acceptedAtMs()),
                    "已受理，正在写入名单，请稍后再查；登记截止前一直没有变成已登记的话，请按原来的款式重新提交登记", false);
        }
        return new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null, "还没有登记", false);
    }

    /** @param verifying 这场发售正处在核对模式（Redis 切过主或重启过），只有 BROKER_CONFIRM 会是 true */
    public record MyRegistration(long dropId, RegistrationStatus status, Long skuId, LocalDateTime acceptedAt,
                                 String message, boolean verifying) {
    }
}
