package com.fairdrop.drop;

import com.fairdrop.common.BizException;
import com.fairdrop.common.PageResult;
import com.fairdrop.registration.RegistrationGate;
import com.fairdrop.skin.SkinRegistry;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 管理端的发售管理：草稿的新建和修改、发布、取消、列表和详情。
 *
 * <pre>
 * 新建 ─► DRAFT ──发布──► PUBLISHED ──抽签──► DRAWN
 *           │                 │
 *           └──取消──► CANCELLED ◄──取消
 * </pre>
 *
 * <p>只有草稿能改。发布时登记窗口预热进了 Redis，登记按 Redis 里的窗口判时间，改库里的时间 Redis 不会跟着变；
 * 款式和名额是用户登记时选的东西，登记开始后再改，已经登记的人选的就不是原来那个款式了。所以发布之后整场不能改，
 * 要改只能取消了重建。
 *
 * <p>改草稿、发布、取消都是条件更新（见 {@link DropMapper}），看影响行数判断这一次有没有改成。
 */
@Service
public class AdminDropService {

    private static final Logger log = LoggerFactory.getLogger(AdminDropService.class);

    private final DropMapper dropMapper;
    private final DropSkuMapper skuMapper;
    private final SkinRegistry skins;
    private final RegistrationGate gate;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final List<PublishHook> hooks;

    private final ApplicationEventPublisher events;
    private final List<CancelHook> cancelHooks;

    public AdminDropService(DropMapper dropMapper, DropSkuMapper skuMapper, SkinRegistry skins,
                            RegistrationGate gate, TransactionTemplate tx, Clock clock, List<PublishHook> hooks, List<CancelHook> cancelHooks,
                            ApplicationEventPublisher events) {
        this.events = events;
        this.cancelHooks = cancelHooks;
        this.hooks = hooks;
        this.dropMapper = dropMapper;
        this.skuMapper = skuMapper;
        this.skins = skins;
        this.gate = gate;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 新建草稿：一行发售加若干行款式，在一个事务里写。款式写到一半失败（比如款式名重复），
     * 前面写进去的发售和款式一起回滚，库里不会留下一场缺了款式的草稿。
     */
    @Transactional
    public DropView createDraft(DropForm form) {
        Drop drop = new Drop();
        copyForm(form, drop);
        // 外壳由部署决定（fairdrop.skin），不让请求填：这个部署只认得当前外壳的规则
        drop.setSkin(skins.activeSkin());
        drop.setStatus(DropStatus.DRAFT);
        dropMapper.insert(drop);
        insertSkus(drop.getId(), form.skus());
        return detail(drop.getId());
    }

    /**
     * 修改草稿：基本信息整体覆盖，款式整组替换（先删后插）。草稿还没有人登记，没有记录引用款式 id，换掉没关系。
     *
     * <p>第一条 SQL 就是带 status = 'DRAFT' 的条件更新，它锁住这一行发售直到事务提交。
     * 同时来的发布要等这把锁：要么这边先提交，发布读到的是改完的草稿；要么发布先提交，这边的条件更新改不到行，回 409。
     */
    @Transactional
    public DropView updateDraft(long dropId, DropForm form) {
        Drop drop = new Drop();
        drop.setId(dropId);
        copyForm(form, drop);
        if (dropMapper.updateDraft(drop) == 0) {
            throw notDraft(dropId, "修改");
        }
        skuMapper.deleteByDropId(dropId);
        insertSkus(dropId, form.skus());
        return detail(dropId);
    }

    /**
     * 发布：DRAFT → PUBLISHED，然后预热登记窗口。
     *
     * <p>先条件更新、再在同一个事务里按库里的数据检查，检查不过就抛异常回滚，状态还是草稿。顺序不能反过来：
     * 先检查后更新的话，检查完、更新前，别人可能刚把草稿的款式清空，发布出去的就是一场没有款式的发售。
     * 条件更新拿到行锁之后，改草稿的事务要么已经提交，要么排在后面，检查看到的就是最终发布出去的数据。
     *
     * <p>这里用 TransactionTemplate 而不是 @Transactional：预热要在事务提交之后做，事务边界得写在方法中间。
     * 把事务部分拆成同一个类里的另一个 @Transactional 方法也不行，类内部互相调用不经过 Spring 的代理，注解不生效。
     */
    public DropView publish(long dropId) {
        Drop published = tx.execute(status -> {
            if (dropMapper.publishDraft(dropId) == 0) {
                throw notDraft(dropId, "发布");
            }
            Drop drop = dropMapper.selectById(dropId);
            List<DropSku> skus = skuMapper.selectByDropId(dropId);
            checkPublishable(drop, skus, now());
            PublishingDrop view = PublishingDrop.of(drop, skus);
            for (PublishHook hook : hooks) {
                hook.onPublishing(view);
            }
            events.publishEvent(new DropPageCache.Published(DropView.of(drop, skus, now())));
            return drop;
        });
        warmRegistrationWindow(published);
        return detail(dropId);
    }

    public DropView cancel(long dropId) {
        return cancel(dropId, null);
    }

    public DropView cancel(long dropId, String reason) {
        tx.executeWithoutResult(s -> {
            Drop drop = dropMapper.lockById(dropId);
            if (drop == null) throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
            if (drop.getStatus() != DropStatus.DRAFT && drop.getStatus() != DropStatus.PUBLISHED) {
                throw BizException.conflict("DROP_NOT_CANCELLABLE",
                        "只有草稿和已发布的发售能取消，这场发售现在是 " + drop.getStatus());
            }
            var view = new CancellingDrop(dropId, drop.getSkin(), drop.getStatus(),
                    reason == null || reason.isBlank() ? null : reason.strip());
            for (CancelHook hook : cancelHooks) hook.onCancelling(view);
            if (dropMapper.cancel(dropId) != 1) throw new IllegalStateException("取消时发售状态已变");
            events.publishEvent(new DropPageCache.Cancelled(dropId));
        });
        return detail(dropId);
    }

    /** 管理端列表：所有外壳、所有状态，可以按状态过滤。 */
    public PageResult<DropView> page(DropStatus status, int page, int size) {
        long total = dropMapper.countByStatus(status);
        List<Drop> drops = dropMapper.selectPage(status, PageResult.offsetOf(page, size), size);
        List<DropSku> skus = skuMapper.selectByDropIds(drops.stream().map(Drop::getId).toList());
        return new PageResult<>(DropView.listOf(drops, skus, now()), total, page, size);
    }

    /** 详情：任何状态、任何外壳的都能看。 */
    public DropView detail(long dropId) {
        Drop drop = requireExists(dropId);
        return DropView.of(drop, skuMapper.selectByDropId(dropId), now());
    }

    /**
     * 发布前的检查，查的是库里的数据，不是哪次请求带来的：草稿可能是很久以前存的，
     * 「截止时间还没过」只有发布这一刻才知道。时间先后和名额在存草稿时已经校验过、表上也有 CHECK 约束，
     * 这里再查一遍，发布的规则写全在一个地方。
     *
     * <p>不满足时回 409：请求本身没有问题，是这场发售现在的样子不能发布。
     */
    static void checkPublishable(Drop drop, List<DropSku> skus, LocalDateTime now) {
        if (!drop.getOpensAt().isBefore(drop.getClosesAt()) || drop.getDrawAt().isBefore(drop.getClosesAt())) {
            throw BizException.conflict("DROP_TIME_INVALID", "时间要满足：开放登记 < 登记截止 ≤ 抽签");
        }
        if (!now.isBefore(drop.getClosesAt())) {
            throw BizException.conflict("DROP_ALREADY_CLOSED", "登记截止时间已经过了，发布出去也没人能登记");
        }
        if (skus.isEmpty()) {
            throw BizException.conflict("DROP_SKUS_EMPTY", "至少要有一个款式才能发布");
        }
        for (DropSku sku : skus) {
            if (sku.getTotalQuota() == null || sku.getTotalQuota() <= 0) {
                throw BizException.conflict("DROP_SKU_QUOTA_INVALID", "款式「" + sku.getName() + "」的名额要大于 0");
            }
        }
    }

    /**
     * 款式逐个插入。同一场发售里款式名重复时，唯一索引 uk_drop_sku_name 拦下后一条，这里转成 400。
     * 这个异常一直抛出 @Transactional 方法，Spring 才会回滚整个事务；在这里吞掉的话，前面写进去的行都会提交。
     */
    private void insertSkus(long dropId, List<DropForm.SkuForm> skus) {
        try {
            for (DropForm.SkuForm sku : skus) {
                skuMapper.insert(DropSku.of(dropId, sku.name().trim(), sku.totalQuota(), sku.priceCents()));
            }
        } catch (DuplicateKeyException e) {
            throw BizException.badRequest("DROP_SKU_NAME_DUPLICATE", "同一场发售里款式名不能重复");
        }
    }

    /**
     * 沿用登记链路的预热（{@link RegistrationGate#warm}）。放在事务提交之后：Redis 不归数据库事务管，
     * 事务回滚了 Redis 里的窗口也撤不回来；也免得行锁一直占着，等 Redis 返回。
     *
     * <p>预热失败不让发布失败：库里已经是 PUBLISHED 了，这时报错，管理员重试只会拿到「不是草稿」。
     * 第一次有人登记时 {@link RegistrationGate#tryAccept} 会从库里把窗口补上。
     */
    private void warmRegistrationWindow(Drop drop) {
        try {
            gate.warm(drop);
        } catch (RuntimeException e) {
            log.warn("发布后预热登记窗口失败，改为首次登记时再预热：dropId={} {}", drop.getId(), e.toString());
        }
    }

    /** 条件更新没改到行：要么没有这场发售，要么它已经不是草稿。再查一次，只是为了给出准确的错误。 */
    private BizException notDraft(long dropId, String action) {
        Drop drop = requireExists(dropId);
        return BizException.conflict("DROP_NOT_DRAFT", "只有草稿能" + action + "，这场发售现在是 " + drop.getStatus());
    }

    private Drop requireExists(long dropId) {
        Drop drop = dropMapper.selectById(dropId);
        if (drop == null) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }

    private static void copyForm(DropForm form, Drop drop) {
        drop.setTitle(form.title().trim());
        drop.setOpensAt(form.opensAt());
        drop.setClosesAt(form.closesAt());
        drop.setDrawAt(form.drawAt());
        drop.setPaymentWindowMinutes(form.paymentWindowMinutes());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
