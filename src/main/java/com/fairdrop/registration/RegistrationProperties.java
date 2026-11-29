package com.fairdrop.registration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 登记链路的配置，前缀 fairdrop.registration。默认值都写在 application.yml 里。
 *
 * @param ackMode          确认点，见 {@link AckMode}
 * @param confirmTimeout   BROKER_CONFIRM 下等 broker 确认的上限，超时返回 202。必须小于 spring.mvc.async.request-timeout
 * @param settleAfterClose 截止后要再等多久，开抽前检查才可能返回 ready：等在途的确认回来，等管理 API 的队列统计刷新；
 *                         SYNC_DB 下等截止前已经判过阶段、还没提交完的 INSERT
 * @param redisRetention   登记窗口和去重位在 Redis 里保留到截止后多久
 * @param publisher        BROKER_CONFIRM 发消息用的线程池
 * @param verify           核对模式的退出检查，见 {@link RegistrationVerifyRecovery}
 */
@Validated
@ConfigurationProperties(prefix = "fairdrop.registration")
public record RegistrationProperties(
        @NotNull AckMode ackMode,
        @NotNull Duration confirmTimeout,
        @NotNull Duration settleAfterClose,
        @NotNull Duration redisRetention,
        @Valid @NotNull Publisher publisher,
        @Valid @NotNull Consumer consumer,
        @Valid @NotNull Rabbit rabbit,
        @Valid @NotNull Stream stream,
        @Valid @NotNull Management management,
        @Valid @NotNull Verify verify) {

    /**
     * BROKER_CONFIRM 发消息的线程池。请求线程只把发送交给它，自己不等建连、握手、发送。
     *
     * @param threads       线程数。正常时一次发送只是往 socket 里写一帧，几个线程就够；broker 那边卡住时，卡住的是这些线程
     * @param queueCapacity 排队上限。满了直接回 202；排到时已经过了截止时刻的不再发
     */
    public record Publisher(@Min(1) int threads, @Min(1) int queueCapacity) {
    }

    /**
     * 两种模式共用的消费端设置。
     *
     * @param enabled        是否启动消费者。关掉后消息只进不出，用来演练「队列没排空不能开抽」
     * @param batchSize      每批最多几条（不超过 500）
     * @param batchMaxWait   凑一批最多等多久，到点不满一批也先写库
     * @param receiveTimeout RabbitMQ 消费者等下一条消息的时间，超过就把手上的先作为一批
     * @param concurrency    RabbitMQ 消费者个数
     * @param dbRetryBackoff    写库失败（库整体写不进去）后第一次重试前等多久，之后每次翻倍。
     *                          这类失败一直重试到写进去为止，不进死信，见 {@link RegistrationWriter}
     * @param dbRetryMaxBackoff 上面那个间隔最多翻到多大
     */
    public record Consumer(
            boolean enabled,
            @Min(1) @Max(500) int batchSize,
            @NotNull Duration batchMaxWait,
            @NotNull Duration receiveTimeout,
            @Min(1) int concurrency,
            @NotNull Duration dbRetryBackoff,
            @NotNull Duration dbRetryMaxBackoff) {
    }

    /** BROKER_CONFIRM 用的交换机和队列。主队列的死信转到 deadLetterExchange，再路由到 deadLetterQueue。 */
    public record Rabbit(
            @NotBlank String exchange,
            @NotBlank String queue,
            @NotBlank String routingKey,
            @NotBlank String deadLetterExchange,
            @NotBlank String deadLetterQueue) {
    }

    /**
     * REDIS_STREAM（对照组）用的 Stream。
     *
     * @param pollInterval  Stream 读空之后隔多久再读，也就是一批最多等多久
     * @param claimIdle     别的消费者领走后超过这个时间还没确认的消息，认为它挂了，转给自己处理
     * @param claimInterval 多久检查一次上面这种消息
     * @param maxDeliveries 同一条消息投递超过这么多次还没处理成功，转进死信 Stream
     */
    public record Stream(
            @NotBlank String key,
            @NotBlank String group,
            @NotBlank String deadLetterKey,
            @NotNull Duration pollInterval,
            @NotNull Duration claimIdle,
            @NotNull Duration claimInterval,
            @Min(1) int maxDeliveries) {
    }

    /**
     * 核对模式（BROKER_CONFIRM）：Redis 换了进程（切主、重启）之后，登记只按库里的行回答成功。
     *
     * @param recoveryInterval  多久检查一次能不能退出：进入核对模式超过 settle-after-close、主队列和死信队列都排空了，
     *                          就按库重建去重位和首次受理记录，然后退出。0 表示不自动检查（测试里手动调）
     * @param restartExemption  Redis 进程换了，但当前进程是重启出来的、没当过从节点，而且发售在它启动之后才开放：
     *                          不进核对模式，只认下当前进程（见 register.lua）。false 时只要换了进程、窗口开着就进
     */
    public record Verify(@NotNull Duration recoveryInterval, boolean restartExemption) {
    }

    /** RabbitMQ 管理 API，开抽前检查用它查队列的 ready / unacked 数。 */
    public record Management(
            @NotBlank String url,
            @NotBlank String vhost,
            @NotBlank String username,
            @NotBlank String password,
            @NotNull Duration timeout) {
    }
}
