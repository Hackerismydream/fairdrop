package com.fairdrop.registration;

import java.util.UUID;

/**
 * 发到 RabbitMQ 的登记消息（JSON）。Stream 对照组里是同样几个字段的 Stream 条目。
 *
 * @param messageId    每次发送一个新的 id，重发也是新 id；去重靠 (dropId, userId) 唯一索引，不靠它
 * @param acceptedAtMs Redis 受理时的时间（epoch 毫秒），落库成 accepted_at
 */
public record RegistrationMessage(String messageId, long dropId, long userId, long skuId, long acceptedAtMs) {

    public static RegistrationMessage create(long dropId, long userId, long skuId, long acceptedAtMs) {
        return new RegistrationMessage(UUID.randomUUID().toString(), dropId, userId, skuId, acceptedAtMs);
    }

    /** 消费端收到的消息是外部输入，字段缺失或不合法就进死信，不尝试写库。 */
    public void validate() {
        if (dropId < 1 || userId < 1 || skuId < 1 || acceptedAtMs < 1) {
            throw new IllegalArgumentException("登记消息字段不合法: dropId=" + dropId + " userId=" + userId
                    + " skuId=" + skuId + " acceptedAtMs=" + acceptedAtMs);
        }
    }
}
