package com.fairdrop.registration.syncdb;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropPhase;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropView.SkuView;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.fairdrop.registration.Registration;
import com.fairdrop.registration.RegistrationMapper;
import com.fairdrop.registration.RegistrationStatus;
import com.fairdrop.registration.SkuLocked;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.Registrant;
import com.fairdrop.skin.SkinRegistry;
import com.fairdrop.user.User;
import com.fairdrop.user.UserService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 同步写库的登记（ack-mode=SYNC_DB）：一次登记在请求线程里从头做到尾，INSERT 提交了才回答成功。
 *
 * <pre>
 * 1. 发售对当前外壳可见？                     否 → 404 DROP_NOT_FOUND
 * 2. 款式属于这场发售？（一次查出全部款式）   否 → 400 SKU_NOT_IN_DROP
 * 3. 用户存在？                               否 → 401
 * 4. 外壳的资格规则（潮玩：完成实名）         否 → 403 REAL_NAME_REQUIRED
 * 5. 按应用的 Clock 取「现在」，判登记阶段    还没开始 → 409 REGISTRATION_NOT_OPEN，已截止 → 409 REGISTRATION_CLOSED
 * 6. INSERT 一行，受理时间就是第 5 步的「现在」 → 200 REGISTERED
 *    撞上 (drop_id, user_id) 唯一索引：这个人已经登记过，查出库里那一行
 *      款式一样   → 200 ALREADY_REGISTERED，款式和受理时间都是库里的
 *      款式不一样 → 409 REGISTRATION_SKU_LOCKED，第一次选的款式不能换（提示里是库里那一行的款式名）
 * </pre>
 *
 * 一人一签只靠唯一索引：不先查「登记过没有」再插。先查再插的话，同一个人同时提交两次，两边都查到「没有」，
 * 两边都会去插；唯一索引让第二条 INSERT 直接失败，失败的那一边再回头查库，回答「已登记」。
 */
@Service
public class SyncDbRegistrationService {

    private final DropQueryService dropQueryService;
    private final UserService userService;
    private final SkinRegistry skins;
    private final RegistrationMapper registrationMapper;
    private final Clock clock;

    public SyncDbRegistrationService(DropQueryService dropQueryService,
                                     UserService userService, SkinRegistry skins,
                                     RegistrationMapper registrationMapper, Clock clock) {
        this.dropQueryService = dropQueryService;
        this.userService = userService;
        this.skins = skins;
        this.registrationMapper = registrationMapper;
        this.clock = clock;
    }

    /**
     * 登记的结果。
     *
     * @param status REGISTERED：这次新写进库的；ALREADY_REGISTERED：库里本来就有
     * @param row    库里的那一行（款式、受理时间都以它为准）
     */
    public record Result(RegistrationStatus status, Registration row) {
    }

    /**
     * 我在这场发售里的登记，GET /me 的响应体。字段和另外两种确认模式的一样，前端按同一套字段显示。
     *
     * @param verifying 总是 false。前端用它显示「系统正在核对」，同步写库没有这种状态
     */
    public record MyRegistration(long dropId, RegistrationStatus status, Long skuId, LocalDateTime acceptedAt,
                                 String message, boolean verifying) {
    }

    /** 登记一场发售。不满足条件时抛 {@link BizException}，由全局异常处理转成 4xx。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result register(long userId, long dropId, long skuId) {
        Drop drop = dropQueryService.lockVisibleForRegistration(dropId);
        List<SkuView> skus = requireSkuOf(drop, skuId);
        User user = userService.require(userId);
        EligibilityResult eligibility = skins.eligibility()
                .check(new Registrant(user.getId(), user.realNameVerified()), drop);
        if (!eligibility.eligible()) {
            throw BizException.forbidden(eligibility.reasonCode(), eligibility.message());
        }

        // 截止就按这台应用实例的时钟判：「现在」早于截止时间才收，正好到截止那一毫秒已经不收。
        // 受理时间也用这同一个「现在」，判阶段用的时刻和写进库的时刻是同一个。
        // 截到毫秒，因为 accepted_at 是 DATETIME(3)：多出来的微秒 MySQL 会四舍五入，
        // 截止前不到 1 毫秒受理的登记，存进库可能正好等于截止时间，看上去像截止后才登记的
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        DropPhase phase = drop.phaseAt(now);
        if (phase == DropPhase.UPCOMING) {
            throw BizException.conflict("REGISTRATION_NOT_OPEN", "登记还没开始");
        }
        if (phase != DropPhase.OPEN) {
            // requireVisible 已经挡掉了草稿和已取消的，剩下的不是登记中就是已截止（已抽签的也算已截止）
            throw BizException.conflict("REGISTRATION_CLOSED", "登记已截止");
        }

        Registration row = Registration.of(dropId, userId, skuId, now);
        try {
            // 返回控制器前，事务将登记行与受理结果一起提交。
            registrationMapper.insert(row);
            return new Result(RegistrationStatus.REGISTERED, row);
        } catch (DuplicateKeyException e) {
            return alreadyRegistered(dropId, userId, skuId, skus);
        }
    }

    /** INSERT 撞上了 (drop_id, user_id) 唯一索引：按库里那一行回答。 */
    private Result alreadyRegistered(long dropId, long userId, long skuId, List<SkuView> skus) {
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing == null) {
            // 撞唯一索引说明库里有这一行，登记又不会被删，查不到只能是哪里出了错
            throw new IllegalStateException("登记撞了唯一索引，却查不到已有的一行：dropId=" + dropId + " userId=" + userId);
        }
        if (existing.getSkuId() != skuId) {
            throw SkuLocked.of(existing.getSkuId(), skus);
        }
        return new Result(RegistrationStatus.ALREADY_REGISTERED, existing);
    }

    /** 一次查出这场发售的全部款式（最多 20 个），判断这次的款式在不在里面；列表留给 409 取款式名。 */
    private List<SkuView> requireSkuOf(Drop drop, long skuId) {
        List<SkuView> skus = dropQueryService.page(drop).skus();
        if (skus.stream().noneMatch(s -> s.id() == skuId)) {
            throw BizException.badRequest("SKU_NOT_IN_DROP", "款式不属于这场发售");
        }
        return skus;
    }

    /** 我在这场发售里的登记，只看库里有没有这一行。 */
    public MyRegistration findMine(long userId, long dropId) {
        dropQueryService.requireVisible(dropId);
        Registration row = registrationMapper.findOne(dropId, userId);
        if (row == null) {
            return new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null, "还没有登记", false);
        }
        return new MyRegistration(dropId, RegistrationStatus.REGISTERED, row.getSkuId(), row.getAcceptedAt(),
                "已登记", false);
    }
}
