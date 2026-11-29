package com.fairdrop.registration;

/**
 * 登记的「确认点」：返回「登记成功」之前，这条登记至少要落到哪里。配置项 fairdrop.registration.ack-mode。
 */
public enum AckMode {

    /**
     * 对照组，相当于原版黑马点评秒杀用 Redis Stream 的做法：去重和 XADD 在同一个 Lua 里，脚本返回就算成功，
     * 再由消费组批量读 Stream 写库。确认点在 Redis 内存里，主从切换会丢掉已经告诉用户成功的登记。
     */
    REDIS_STREAM,

    /**
     * 正式方案（默认）：Lua 去重通过后，把登记消息发到持久化的 RabbitMQ 队列，等 broker 的 publisher confirm
     * 回来（持久消息写盘后才确认）才返回成功；确认失败或超时返回 202「处理中」。
     */
    BROKER_CONFIRM,

    /**
     * 同步写库：请求线程里判阶段、判资格，INSERT 一行，提交了才返回成功。一人一签靠 (drop_id, user_id) 唯一索引，
     * 截止和受理时间都看应用的 Clock。不用 Redis 去重，不走 MQ，不回 202。
     * 实现在 {@link com.fairdrop.registration.syncdb} 包里，登记接口换成那里的 SyncDbRegistrationController。
     */
    SYNC_DB
}
