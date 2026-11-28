package com.fairdrop.registration.readiness;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.registration.AckMode;
import com.fairdrop.registration.RegistrationGate;
import com.fairdrop.registration.RegistrationMapper;
import com.fairdrop.registration.RegistrationProperties;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;

/** 开抽前检查：把各处的数查齐，交给 {@link DrawReadinessRules} 判断。 */
@Service
public class DrawReadinessService {

    static final String BITCOUNT_NOTE = "BITCOUNT 只做监控对比，不是事实来源：切主会丢位（库里比它多是正常的），"
            + "确认失败的人也占着位（它比库里多的部分，要核对是不是已经告诉用户「处理中」的那些）";

    private final DropMapper dropMapper;
    private final RegistrationMapper registrationMapper;
    private final RegistrationGate gate;
    private final RabbitQueueProbe rabbit;
    private final StreamBacklogProbe stream;
    private final RegistrationProperties properties;

    public DrawReadinessService(DropMapper dropMapper, RegistrationMapper registrationMapper, RegistrationGate gate,
                                RabbitQueueProbe rabbit, StreamBacklogProbe stream,
                                RegistrationProperties properties) {
        this.dropMapper = dropMapper;
        this.registrationMapper = registrationMapper;
        this.gate = gate;
        this.rabbit = rabbit;
        this.stream = stream;
        this.properties = properties;
    }

    public DrawReadinessView check(long dropId) {
        Drop drop = dropMapper.selectById(dropId);
        if (drop == null) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        long redisNow = gate.redisTimeMillis();
        long closesAt = gate.toEpochMillis(drop.getClosesAt());
        long settleMs = properties.settleAfterClose().toMillis();

        QueueDepth main = rabbit.depth(properties.rabbit().queue());
        QueueDepth dead = rabbit.depth(properties.rabbit().deadLetterQueue());
        StreamBacklog backlog = stream.backlog();
        // 先查队列、后数库：队列空了之后再数，数到的才包含所有已确认的登记
        long dbCount = registrationMapper.countByDrop(dropId);
        long bitCount = gate.bitCount(dropId);

        DrawReadinessRules.Verdict verdict = DrawReadinessRules.evaluate(redisNow, closesAt, settleMs,
                main, dead, backlog);
        return new DrawReadinessView(dropId, properties.ackMode(), gate.toBusinessTime(redisNow),
                drop.getClosesAt(), verdict.deadlinePassed(), settleMs, verdict.settled(),
                main, dead, backlog, dbCount, bitCount, BITCOUNT_NOTE, verdict.ready(), verdict.reasons());
    }

    /**
     * @param redisTime        做判断时 Redis 的时间
     * @param dbRegistrations  数据库里这场发售的登记数，开抽以它为准
     * @param redisBitcount    去重位里 1 的个数，只做监控对比
     */
    public record DrawReadinessView(long dropId, AckMode ackMode, LocalDateTime redisTime, LocalDateTime closesAt,
                                    boolean deadlinePassed, long settleAfterCloseMillis, boolean settled,
                                    QueueDepth mainQueue, QueueDepth deadLetterQueue, StreamBacklog stream,
                                    long dbRegistrations, long redisBitcount, String bitcountNote,
                                    boolean ready, List<String> reasons) {
    }
}
