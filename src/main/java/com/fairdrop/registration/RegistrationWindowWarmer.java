package com.fairdrop.registration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcProperties;
import org.springframework.stereotype.Component;

/**
 * 启动时做两件事：
 * <ol>
 *   <li>检查 confirm-timeout 比 Spring MVC 的异步请求超时短，否则用户在确认超时之前就拿到 503；</li>
 *   <li>把已发布、还没截止的发售的登记窗口预热进 Redis（覆盖旧值，数据库是窗口的事实来源）。</li>
 * </ol>
 * 启动之后新建或改了时间的发售，第一次有人登记时由 {@link RegistrationGate#tryAccept} 从数据库补上。
 * 已经预热过的窗口不会自动跟着数据库变：改发售时间的管理接口（后续章节）要在改完之后调 {@link RegistrationGate#warm}。
 */
@Component
public class RegistrationWindowWarmer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RegistrationWindowWarmer.class);
    private static final int LIMIT = 1000;

    private final DropMapper dropMapper;
    private final RegistrationGate gate;
    private final Clock clock;

    public RegistrationWindowWarmer(DropMapper dropMapper, RegistrationGate gate, Clock clock,
                                    RegistrationProperties properties, WebMvcProperties mvc) {
        this.dropMapper = dropMapper;
        this.gate = gate;
        this.clock = clock;
        Duration asyncTimeout = mvc.getAsync().getRequestTimeout();
        if (asyncTimeout != null && properties.confirmTimeout().compareTo(asyncTimeout) >= 0) {
            throw new IllegalStateException("fairdrop.registration.confirm-timeout（" + properties.confirmTimeout()
                    + "）必须小于 spring.mvc.async.request-timeout（" + asyncTimeout + "）");
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        // 这里用本机时钟只是挑「哪些发售值得预热」，多预热几场无害；截止判断在 Lua 里用 Redis 时钟
        List<Drop> drops = dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                .eq(Drop::getStatus, DropStatus.PUBLISHED)
                .gt(Drop::getClosesAt, LocalDateTime.now(clock).minusMinutes(5))
                .last("LIMIT " + LIMIT));
        try {
            drops.forEach(gate::warm);
            log.info("登记窗口预热完成：{} 场发售", drops.size());
        } catch (RuntimeException e) {
            // Redis 暂时连不上不影响启动：第一次有人登记时会再从数据库补上
            log.warn("登记窗口预热失败，改为首次登记时再预热：{}", e.toString());
        }
    }
}
