package com.fairdrop.bench;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.DrawConfiguration;
import com.fairdrop.draw.DrawRoster;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.registration.AckMode;
import com.fairdrop.registration.RegistrationGate;
import com.fairdrop.registration.RegistrationProperties;
import com.fairdrop.skin.SkinRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 只给压测用（bench profile）的管理接口，在 /api/admin 下，要 ADMIN。
 *
 * <ul>
 *   <li>POST /api/admin/bench/drops：新建一场正在登记的发售（当前外壳，两个款式），并预热登记窗口；</li>
 *   <li>POST /api/admin/bench/drops/{id}/close：把截止时间改到「Redis 现在 + delayMs」，同时改数据库和 Redis 里的窗口。</li>
 * </ul>
 * 截止时间留一点余量（默认 1 秒）再生效：先把数据库和 Redis 窗口都改好，到点由 register.lua 按 Redis 时钟拒收。
 * 如果直接取「现在」，改窗口之前的那几毫秒里还会有登记被受理，受理时间却晚于截止时间。
 *
 * <p>SYNC_DB 的登记接口按应用的 Clock 判阶段，这两个接口里的「现在」也跟着换成应用的 Clock。
 */
@RestController
@Profile("bench")
@RequestMapping("/api/admin/bench/drops")
public class BenchController {

    private static final Duration WINDOW = Duration.ofHours(2);

    private final DropMapper dropMapper;
    private final DrawRoster roster;
    private final DrawConfiguration drawConfiguration;
    private final DropSkuMapper skuMapper;
    private final RegistrationGate gate;
    private final SkinRegistry skins;
    private final TransactionTemplate tx;
    private final AckMode ackMode;
    private final Clock clock;

    public BenchController(DropMapper dropMapper, DropSkuMapper skuMapper, RegistrationGate gate, SkinRegistry skins,
                           TransactionTemplate tx, Environment env, RegistrationProperties properties, Clock clock,
                           DrawConfiguration drawConfiguration, DrawRoster roster) {
        if (!env.matchesProfiles("dev")) {
            // bench 会签出大量 token、提供改截止时间的接口，只允许和本机开发环境一起用
            throw new IllegalStateException("bench profile 只能和 dev 一起用：--spring.profiles.active=dev,bench");
        }
        this.dropMapper = dropMapper;
        this.roster = roster;
        this.drawConfiguration = drawConfiguration;
        this.skuMapper = skuMapper;
        this.gate = gate;
        this.skins = skins;
        this.tx = tx;
        this.ackMode = properties.ackMode();
        this.clock = clock;
    }

    /** 登记接口判阶段用的那个钟的当前时间（epoch 毫秒）：SYNC_DB 是应用的 Clock，另外两种是 Redis 的 TIME。 */
    private long registrationClockMillis() {
        return ackMode == AckMode.SYNC_DB ? clock.millis() : gate.redisTimeMillis();
    }

    public record BenchDrop(long dropId, List<Long> skuIds, LocalDateTime opensAt, LocalDateTime closesAt) {
    }

    public record Closed(long dropId, LocalDateTime closesAt, long closesAtMs) {
    }

    @PostMapping
    public BenchDrop create(
            @RequestParam(defaultValue = "压测发售") String title,
            @RequestParam(defaultValue = "-60") long opensInSeconds,
            @RequestParam(required = false) Long drawInSeconds,
            @RequestParam(required = false) Integer quota,
            @RequestParam(defaultValue = "0") int priceCents,
            @RequestParam(defaultValue = "30") int paymentWindowMinutes) {
        long drawOffset = drawInSeconds == null ? (quota == null ? 10800 : 150) : drawInSeconds;
        if (opensInSeconds < -86400
                || opensInSeconds > 3600
                || drawOffset < opensInSeconds + 60
                || drawOffset > 86400) {
            throw BizException.badRequest("BENCH_WINDOW_INVALID", "演练发售时间超出范围");
        }
        if ((quota != null && quota < 1) || priceCents < 0 || priceCents > 10_000_000
                || paymentWindowMinutes < 1 || paymentWindowMinutes > 1440) {
            throw BizException.badRequest("INVALID_REQUEST", "名额、金额或付款窗口超出范围");
        }
        // 开放时间按 Redis 时钟往前推 1 分钟：register.lua 用 Redis 的 TIME 判窗口（SYNC_DB 按应用的 Clock）
        LocalDateTime now = gate.toBusinessTime(registrationClockMillis());
        Drop drop = new Drop();
        drop.setTitle(title.length() > 100 ? title.substring(0, 100) : title);
        drop.setSkin(skins.activeSkin());
        drop.setOpensAt(now.plusSeconds(opensInSeconds));
        drop.setClosesAt(now.plusSeconds(Math.min(WINDOW.toSeconds(), drawOffset - 30)));
        drop.setDrawAt(now.plusSeconds(drawOffset));
        drop.setPaymentWindowMinutes(paymentWindowMinutes);
        drop.setStatus(DropStatus.PUBLISHED);
        List<Long> skuIds = tx.execute(status -> {
            dropMapper.insert(drop);
            DropSku a = DropSku.of(drop.getId(), "压测款 A", quota == null ? 1000 : quota, priceCents);
            skuMapper.insert(a);
            if (quota != null) {
                drawConfiguration.pinPublished(drop.getId());
                return List.of(a.getId());
            }
            DropSku b = DropSku.of(drop.getId(), "压测款 B", 100);
            skuMapper.insert(b);
            drawConfiguration.pinPublished(drop.getId());
            return List.of(a.getId(), b.getId());
        });
        gate.warm(drop);
        return new BenchDrop(drop.getId(), skuIds, drop.getOpensAt(), drop.getClosesAt());
    }

    @PostMapping("/{dropId}/close")
    public Closed close(@PathVariable long dropId, @RequestParam(defaultValue = "1000") long delayMs) {
        if (delayMs < 200 || delayMs > 60_000) {
            throw BizException.badRequest("BENCH_DELAY_INVALID", "delayMs 要在 200 到 60000 之间");
        }
        Drop drop = dropMapper.selectById(dropId);
        if (drop == null) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        long closesAtMs = registrationClockMillis() + delayMs;
        LocalDateTime closesAt = gate.toBusinessTime(closesAtMs);
        if (!closesAt.isBefore(drop.getClosesAt())) {
            throw BizException.conflict("BENCH_ALREADY_CLOSING", "这场发售的截止时间已经比这次要改的早");
        }
        drop.setClosesAt(closesAt);
        if (!roster.closeForBench(dropId, closesAt)) {
            throw BizException.conflict("BENCH_ALREADY_CLOSING", "截止时间已变更或名单已经冻结");
        }
        gate.warm(drop);
        return new Closed(dropId, closesAt, closesAtMs);
    }
}
