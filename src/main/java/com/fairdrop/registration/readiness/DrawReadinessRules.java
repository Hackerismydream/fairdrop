package com.fairdrop.registration.readiness;

import java.util.ArrayList;
import java.util.List;

/**
 * 开抽条件，纯函数，方便单测。全部满足才 ready：
 * <ol>
 *   <li>按 Redis 时钟已过截止时间（截止后一律拒收新登记）；</li>
 *   <li>截止后又过了静置期：截止前一瞬间受理的登记，消息可能还在路上、确认还没回来；
 *       管理 API 的队列统计也要等它刷新到截止之后；</li>
 *   <li>主队列、死信队列的 ready 和 unacked 都是 0。消费端提交数据库之后才 ack，所以队列空了，
 *       就说明所有 broker 确认过的登记要么落了库、要么被唯一索引判成了重复。死信不空说明有登记没落库，要人处理；</li>
 *   <li>对照组 Stream 的 pending、未投递数、死信长度都是 0；</li>
 *   <li>上面这些都查得到。查不到就当没排空，宁严勿松。</li>
 * </ol>
 * 两条通道都看，不只看当前模式的那条：中途切换过确认模式的话，另一条通道里可能还有没落库的登记。
 * 队列和 Stream 是所有发售共用的，任何一场发售的消息没排空，这场都判成未就绪。
 *
 * <p>Redis BITCOUNT 不参与判断：切主会丢位，确认失败的人也占着位，它只用来和数据库行数做监控对比。
 *
 * <p>SYNC_DB 用 {@link #evaluateSyncDb}：前两条换成按应用的 Clock 判，后三条一样。
 */
public final class DrawReadinessRules {

    private DrawReadinessRules() {
    }

    public record Verdict(boolean deadlinePassed, boolean settled, boolean ready, List<String> reasons) {
    }

    public static Verdict evaluate(long redisNowMs, long closesAtMs, long settleMs,
                                   QueueDepth mainQueue, QueueDepth deadLetterQueue, StreamBacklog stream) {
        List<String> reasons = new ArrayList<>();
        boolean deadlinePassed = redisNowMs >= closesAtMs;
        boolean settled = redisNowMs >= closesAtMs + settleMs;
        if (!deadlinePassed) {
            reasons.add("还没到截止时间（按 Redis 时钟，还差 " + humanize(closesAtMs - redisNowMs) + "）");
        } else if (!settled) {
            reasons.add("截止后静置期还没过（还差 " + humanize(closesAtMs + settleMs - redisNowMs)
                    + "）：要等截止前受理的登记拿到确认、等管理 API 的队列统计刷新");
        }
        checkQueue("主队列", mainQueue, reasons);
        checkQueue("死信队列", deadLetterQueue, reasons);
        checkStream(stream, reasons);
        return new Verdict(deadlinePassed, settled, reasons.isEmpty(), List.copyOf(reasons));
    }

    /**
     * SYNC_DB 的开抽条件。和 {@link #evaluate} 只差前两条：
     * <ol>
     *   <li>按应用的 Clock 判截止：SYNC_DB 的登记接口就是按它拒收的，这里看同一个钟；</li>
     *   <li>静置期等的不是确认（没有确认），是截止前已经判过阶段、还没提交完的 INSERT。</li>
     * </ol>
     * 队列和 Stream 照样要排空：SYNC_DB 不往里面写，平时都是 0，这几条不用等；但两种消费者在哪种模式下都常驻，
     * 从别的模式切过来的话，里面剩下的登记还会落库，没排空就开抽会漏掉它们。
     *
     * @param appNowMs 应用 Clock 的当前时间（epoch 毫秒）
     */
    public static Verdict evaluateSyncDb(long appNowMs, long closesAtMs, long settleMs,
                                         QueueDepth mainQueue, QueueDepth deadLetterQueue, StreamBacklog stream) {
        List<String> reasons = new ArrayList<>();
        boolean deadlinePassed = appNowMs >= closesAtMs;
        boolean settled = appNowMs >= closesAtMs + settleMs;
        if (!deadlinePassed) {
            reasons.add("还没到截止时间（按应用时钟，还差 " + humanize(closesAtMs - appNowMs) + "）");
        } else if (!settled) {
            reasons.add("截止后静置期还没过（还差 " + humanize(closesAtMs + settleMs - appNowMs)
                    + "）：要等截止前已经受理、还没提交完的登记写进库");
        }
        checkQueue("主队列", mainQueue, reasons);
        checkQueue("死信队列", deadLetterQueue, reasons);
        checkStream(stream, reasons);
        return new Verdict(deadlinePassed, settled, reasons.isEmpty(), List.copyOf(reasons));
    }

    static String humanize(long ms) {
        if (ms < 1000) {
            return ms + " 毫秒";
        }
        long seconds = ms / 1000;
        if (seconds < 60) {
            return seconds + " 秒";
        }
        if (seconds < 3600) {
            return seconds / 60 + " 分 " + seconds % 60 + " 秒";
        }
        return seconds / 3600 + " 小时 " + seconds % 3600 / 60 + " 分";
    }

    private static void checkStream(StreamBacklog stream, List<String> reasons) {
        if (!stream.known()) {
            reasons.add("Stream 查询失败：" + stream.error());
            return;
        }
        if (stream.pending() > 0) {
            reasons.add("Stream 还有 " + stream.pending() + " 条已投递未确认（pending）");
        }
        if (stream.undelivered() < 0) {
            reasons.add("Stream 未投递条数算不出来（XINFO GROUPS 的 lag 为空）");
        } else if (stream.undelivered() > 0) {
            reasons.add("Stream 还有 " + stream.undelivered() + " 条没投递给消费组");
        }
        if (stream.deadLetterLength() > 0) {
            reasons.add("Stream 死信有 " + stream.deadLetterLength() + " 条，处理完才能开抽");
        }
    }

    private static void checkQueue(String label, QueueDepth q, List<String> reasons) {
        if (!q.known()) {
            reasons.add(label + " " + q.name() + " 查询失败：" + q.error());
            return;
        }
        if (q.ready() > 0) {
            reasons.add(label + " " + q.name() + " 还有 " + q.ready() + " 条未投递（ready）");
        }
        if (q.unacked() > 0) {
            reasons.add(label + " " + q.name() + " 还有 " + q.unacked() + " 条已投递未确认（unacked）");
        }
    }
}
