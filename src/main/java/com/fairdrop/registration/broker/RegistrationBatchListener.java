package com.fairdrop.registration.broker;

import com.fairdrop.registration.Registration;
import com.fairdrop.registration.RegistrationGate;
import com.fairdrop.registration.RegistrationMessage;
import com.fairdrop.registration.RegistrationWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareBatchMessageListener;
import org.springframework.stereotype.Component;

/**
 * BROKER_CONFIRM 的消费端：一批消息 → 一条多行 INSERT → 提交后 ack。
 *
 * <ul>
 *   <li>解析不了、字段不合法的消息单独 nack(requeue=false) 进死信，不连累同一批的其他消息；</li>
 *   <li>写库时的数据类错误（坏行）nack 进死信；</li>
 *   <li>库整体写不进去（连不上、只读、超时……）时不进死信：{@link RegistrationWriter} 在这个线程上退避重试，
 *       这批消息一直是 unacked，库恢复后写进去再 ack。通道断了（容器在停、broker 断开）就放弃，什么都不确认，
 *       broker 会把这批重新投递；</li>
 *   <li>重复登记（撞唯一索引）算成功，照常 ack。</li>
 * </ul>
 * 容器是 MANUAL 确认模式：这里抛出的异常容器不会替我们 nack，所以所有路径都要自己 ack 或 nack。
 */
@Component
public class RegistrationBatchListener implements ChannelAwareBatchMessageListener {

    private static final Logger log = LoggerFactory.getLogger(RegistrationBatchListener.class);

    private final ObjectMapper objectMapper;
    private final RegistrationWriter writer;
    private final RegistrationGate gate;

    public RegistrationBatchListener(ObjectMapper objectMapper, RegistrationWriter writer, RegistrationGate gate) {
        this.objectMapper = objectMapper;
        this.writer = writer;
        this.gate = gate;
    }

    @Override
    public void onMessageBatch(List<Message> messages, Channel channel) {
        List<Message> parsed = new ArrayList<>(messages.size());
        List<Registration> rows = new ArrayList<>(messages.size());
        // 已经 ack 或 nack 过的 tag；意外出错时只 nack 剩下的，重复确认同一个 tag 会让通道报错关闭
        Set<Long> settled = new HashSet<>();
        try {
            for (Message m : messages) {
                try {
                    RegistrationMessage reg = objectMapper.readValue(m.getBody(), RegistrationMessage.class);
                    reg.validate();
                    rows.add(Registration.of(reg.dropId(), reg.userId(), reg.skuId(),
                            gate.toBusinessTime(reg.acceptedAtMs())));
                    parsed.add(m);
                } catch (IOException | IllegalArgumentException e) {
                    log.warn("登记消息格式不对，进死信：messageId={} {}", m.getMessageProperties().getMessageId(),
                            e.getClass().getSimpleName());
                    channel.basicNack(tag(m), false, false);
                    settled.add(tag(m));
                }
            }
            if (rows.isEmpty()) {
                return;
            }
            RegistrationWriter.Outcome outcome;
            try {
                outcome = writer.write(rows, channel::isOpen);
            } catch (RegistrationWriter.Abandoned e) {
                log.warn("登记写库还没成功、通道已经断开：这批 {} 条不确认，等 broker 重新投递", rows.size());
                return;
            }
            long lastSucceeded = -1;
            for (int i = 0; i < parsed.size(); i++) {
                long tag = tag(parsed.get(i));
                if (outcome.failed().get(i)) {
                    channel.basicNack(tag, false, false);
                    settled.add(tag);
                } else {
                    lastSucceeded = Math.max(lastSucceeded, tag);
                }
            }
            // 失败的已经单独 nack 过；剩下的都成功了，用 multiple=true 一次确认到这一批里最大的成功 tag
            if (lastSucceeded >= 0) {
                channel.basicAck(lastSucceeded, true);
            }
            if (log.isDebugEnabled()) {
                log.debug("登记批量落库：收到 {} 条，成功 {} 条，进死信 {} 条", messages.size(),
                        parsed.size() - outcome.failed().cardinality(),
                        messages.size() - parsed.size() + outcome.failed().cardinality());
            }
        } catch (InterruptedException e) {
            // 应用在关闭：这批没处理完的消息不 ack，连接关掉后 broker 会重新投递
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            // 通道坏了，ack/nack 都发不出去；这批没确认的消息在通道关闭后会被重新投递
            log.warn("登记消息确认失败，通道异常：{}", e.toString());
        } catch (RuntimeException e) {
            // 写库的错误到不了这里（RegistrationWriter 全部接住了），这里只剩代码本身的问题
            log.error("登记批量消费出现意外错误，这批未确认的消息进死信", e);
            for (Message m : messages) {
                if (!settled.contains(tag(m))) {
                    try {
                        channel.basicNack(tag(m), false, false);
                    } catch (IOException | RuntimeException nackFailed) {
                        // 通道已经坏了：没确认的消息在通道关闭后会被重新投递
                        return;
                    }
                }
            }
        }
    }

    private static long tag(Message m) {
        return m.getMessageProperties().getDeliveryTag();
    }

    @Override
    public void onMessage(Message message, Channel channel) {
        // 容器开了 consumerBatchEnabled，只会调用 onMessageBatch
        throw new UnsupportedOperationException("只支持批量消费");
    }
}
