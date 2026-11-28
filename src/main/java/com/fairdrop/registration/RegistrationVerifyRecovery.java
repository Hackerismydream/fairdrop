package com.fairdrop.registration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.registration.readiness.QueueDepth;
import com.fairdrop.registration.readiness.RabbitQueueProbe;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 核对模式的退出（只有 BROKER_CONFIRM）。每隔 verify.recovery-interval 检查一遍还开着的发售，满足下面三条就
 * 按库重建去重位和首次受理记录，再退出核对模式：
 * <ol>
 *   <li>窗口里记的 runId 就是当前 Redis 进程：verifySince 是从这个进程接手时记的；</li>
 *   <li>从 verifySince 起已经过了 settle-after-close：切主前受理的消息，到这时要么已经确认进了队列，要么已经超时
 *       回了 202，再加上管理 API 统计的采样延迟。和截止后的静置期是同一个道理，所以用同一个配置；</li>
 *   <li>主队列和死信队列都是空的（ready、unacked 都是 0）：切主前进了队列的消息都已经落库，
 *       库里每个人的那一行就是他的最终款式。</li>
 * </ol>
 * 重建是拿库里的行覆盖 Redis（行写进去就不会再变，覆盖总是对的）。重建完由 verify_leave.lua 退出，
 * 它再核对一次 verifySince 和进程身份：检查期间又切了主，这次就不退出，等下一轮。
 *
 * <p>为什么不能早点退出：退出之后又按 Redis 的首次受理记录回答成功。切主前还在队列里排着的消息没落库时，
 * 新主上那个人的记录可能是切主之后才记的另一个款式，按它回 200 就和最后落库的对不上。
 *
 * <p>几个实例同时跑也没关系：重建是幂等的覆盖，退出只会有一个成功。
 */
@Component
public class RegistrationVerifyRecovery implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RegistrationVerifyRecovery.class);
    private static final int LIMIT = 1000;

    private final DropMapper dropMapper;
    private final RegistrationGate gate;
    private final RegistrationMapper registrationMapper;
    private final RabbitQueueProbe rabbit;
    private final Clock clock;
    private final RegistrationProperties properties;
    private final long intervalMillis;

    private ScheduledExecutorService scheduler;

    public RegistrationVerifyRecovery(DropMapper dropMapper, RegistrationGate gate,
                                      RegistrationMapper registrationMapper, RabbitQueueProbe rabbit, Clock clock,
                                      RegistrationProperties properties) {
        this.dropMapper = dropMapper;
        this.gate = gate;
        this.registrationMapper = registrationMapper;
        this.rabbit = rabbit;
        this.clock = clock;
        this.properties = properties;
        this.intervalMillis = properties.verify().recoveryInterval().toMillis();
    }

    /** 检查一遍还开着的发售，能退出核对模式的就退出。返回这次退出了几场。 */
    public int recoverOnce() {
        // 和预热一样，本机时钟只用来挑「哪些发售要看」，多看几场无害
        List<Drop> drops = dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                .eq(Drop::getStatus, DropStatus.PUBLISHED)
                .gt(Drop::getClosesAt, LocalDateTime.now(clock).minusMinutes(5))
                .last("LIMIT " + LIMIT));
        int left = 0;
        for (Drop drop : drops) {
            if (tryLeave(drop.getId())) {
                left++;
            }
        }
        return left;
    }

    private boolean tryLeave(long dropId) {
        RegistrationGate.VerifyState state = gate.verifyState(dropId);
        if (!state.verifying()) {
            return false;
        }
        String blocked = blockedBy(state);
        if (blocked != null) {
            log.debug("登记核对模式还不能退出：dropId={} {}", dropId, blocked);
            return false;
        }
        List<Registration> rows = registrationMapper.findAllByDrop(dropId);
        gate.restoreFromDb(dropId, rows);
        if (!gate.leaveVerify(dropId, state.verifySince(), state.runId())) {
            log.info("登记核对模式这次没退出：dropId={} 检查期间又换了 Redis 进程，或者别的实例已经退出过", dropId);
            return false;
        }
        log.info("登记退出核对模式：dropId={} 按库重建了 {} 人的去重位和首次受理记录（进入核对模式的 Redis 时间 {}）",
                dropId, rows.size(), state.verifySince());
        return true;
    }

    /** 还不能退出的原因；能退出时返回 null。 */
    private String blockedBy(RegistrationGate.VerifyState state) {
        if (!state.stampedByCurrentProcess()) {
            return "窗口记的不是当前 Redis 进程，等下一次登记把进入时间重记成现在";
        }
        long settledAt = state.verifySinceMs() + properties.settleAfterClose().toMillis();
        if (state.redisNowMs() < settledAt) {
            return "进入核对模式还不到 settle-after-close，还差 " + (settledAt - state.redisNowMs()) + "ms";
        }
        for (String queue : List.of(properties.rabbit().queue(), properties.rabbit().deadLetterQueue())) {
            QueueDepth depth = rabbit.depth(queue);
            if (depth.error() != null) {
                return queue + " 查不到积压：" + depth.error();
            }
            if (depth.ready() > 0 || depth.unacked() > 0) {
                return queue + " 还有 " + depth.ready() + " 条待投递、" + depth.unacked() + " 条未确认";
            }
        }
        return null;
    }

    private void recoverQuietly() {
        try {
            recoverOnce();
        } catch (RuntimeException e) {
            // Redis、库、管理 API 暂时不可用：留在核对模式，下一轮再试
            log.warn("登记核对模式的退出检查失败，下一轮再试：{}", e.toString());
        }
    }

    @Override
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "registration-verify-recovery");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::recoverQuietly, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        if (scheduler == null) {
            return;
        }
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        scheduler = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return scheduler != null;
    }

    /** 对照组不用核对模式；间隔是 0 时不在后台跑（测试里手动调 {@link #recoverOnce()}）。 */
    @Override
    public boolean isAutoStartup() {
        return intervalMillis > 0 && properties.ackMode() == AckMode.BROKER_CONFIRM;
    }
}
