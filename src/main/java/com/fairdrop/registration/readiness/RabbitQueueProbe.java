package com.fairdrop.registration.readiness;

import com.fairdrop.registration.RegistrationProperties;
import java.util.Map;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 查 RabbitMQ 队列积压：ready、unacked 走管理 API（GET /api/queues/{vhost}/{name}），
 * 再用 AMQP 被动声明拿一个实时的 ready 数交叉核对。
 *
 * <p>为什么要交叉核对：管理 API 的队列计数是 broker 定期采样的。实测（RabbitMQ 4.3.6）消息进队后，管理 API
 * 还显示 0 的时间：默认配置 4.23–9.27 秒；compose 里设了 collect_statistics_interval = 1000 以后 4.14–5.33 秒
 * （见 docs/design.md「开抽前检查」）。只看它的话，「刚进队的登记」会被当成「已排空」。
 */
@Component
public class RabbitQueueProbe {

    private final RestClient management;
    private final AmqpAdmin rabbitAdmin;
    private final String vhost;

    public RabbitQueueProbe(RegistrationProperties properties, AmqpAdmin rabbitAdmin) {
        RegistrationProperties.Management m = properties.management();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(m.timeout());
        factory.setReadTimeout(m.timeout());
        this.management = RestClient.builder()
                .baseUrl(m.url())
                .requestFactory(factory)
                .defaultHeaders(h -> h.setBasicAuth(m.username(), m.password()))
                .build();
        this.rabbitAdmin = rabbitAdmin;
        this.vhost = m.vhost();
    }

    public QueueDepth depth(String queue) {
        Map<?, ?> stats;
        try {
            // 变量值会被严格编码：vhost 「/」变成 %2F，不会被当成路径分隔符
            stats = management.get().uri("/api/queues/{vhost}/{queue}", vhost, queue)
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return QueueDepth.failed(queue, "队列不存在");
            }
            return QueueDepth.failed(queue, "管理 API 返回 " + e.getStatusCode().value());
        } catch (RestClientException e) {
            return QueueDepth.failed(queue, "管理 API 不可用: " + e.getClass().getSimpleName());
        }
        if (stats == null || !(stats.get("messages_ready") instanceof Number ready)
                || !(stats.get("messages_unacknowledged") instanceof Number unacked)) {
            // 刚声明的队列在第一次采样之前没有这两个字段
            return QueueDepth.failed(queue, "管理 API 还没有这个队列的统计");
        }
        QueueInformation live;
        try {
            live = rabbitAdmin.getQueueInfo(queue);
        } catch (RuntimeException e) {
            return QueueDepth.failed(queue, "AMQP 被动声明失败: " + e.getClass().getSimpleName());
        }
        if (live == null) {
            return QueueDepth.failed(queue, "队列不存在");
        }
        long readyNow = Math.max(ready.longValue(), live.getMessageCount());
        return new QueueDepth(queue, readyNow, unacked.longValue(), live.getConsumerCount(), null);
    }
}
