package com.fairdrop.registration.broker;

import java.util.function.Supplier;
import org.springframework.amqp.rabbit.connection.CorrelationData;

/**
 * 带「写进 socket 之前最后再问一次」的 CorrelationData。
 *
 * <p>RabbitTemplate 拿到连接和通道之后、把消息写进 socket 之前，会调用发送前处理器
 * （见 {@link RegistrationBrokerConfig#registrationPublisherConnection}）。处理器问它还要不要发：
 * 返回了原因就抛 {@link PublishAbortedException}，这条消息不发，也不会登记待确认。
 * 拿连接、开通道都可能卡很久（建连、握手、broker 阻塞），卡完之后再决定发不发，靠的就是这一步。
 */
public class GuardedCorrelationData extends CorrelationData {

    private final Supplier<String> abortReason;

    /** @param abortReason 不该再发时返回原因，可以发时返回 null */
    public GuardedCorrelationData(String id, Supplier<String> abortReason) {
        super(id);
        this.abortReason = abortReason;
    }

    public String abortReason() {
        return abortReason.get();
    }
}
