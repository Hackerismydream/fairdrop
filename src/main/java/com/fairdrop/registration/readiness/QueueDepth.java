package com.fairdrop.registration.readiness;

/**
 * 一条 RabbitMQ 队列的积压。
 *
 * @param ready     还没投递给消费者的条数。取管理 API 和 AMQP 被动声明两者里大的那个：
 *                  管理 API 的数是采样的（实测最长约 5 秒才更新），被动声明是实时的，但只给得出 ready
 * @param unacked   已投递、消费者还没确认的条数。只有管理 API 给得出，有采样延迟，靠「截止后静置期」兜住
 * @param consumers 当前消费者个数（实时）
 * @param error     查询失败时的原因；不为 null 时其余数字不可信
 */
public record QueueDepth(String name, long ready, long unacked, long consumers, String error) {

    static QueueDepth failed(String name, String error) {
        return new QueueDepth(name, -1, -1, -1, error);
    }

    boolean known() {
        return error == null;
    }
}
