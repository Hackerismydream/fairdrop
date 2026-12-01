package com.fairdrop.bench;

import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 浏览器先核对同人的生成中卡片，再让这个 bench 进程消费真实队列。 */
@Profile("dev & bench")
@ConditionalOnProperty(name = "fairdrop.bench.fcfs-web-gate", havingValue = "true")
@RestController
class FcfsWebBenchController {
    private final RabbitListenerEndpointRegistry listeners;

    FcfsWebBenchController(RabbitListenerEndpointRegistry listeners) {
        this.listeners = listeners;
    }

    @PostMapping("/api/admin/bench/fcfs-consumer/start")
    Map<String, Boolean> start() {
        var consumer = listeners.getListenerContainer("fcfs-orders");
        consumer.start();
        return Map.of("running", consumer.isRunning());
    }
}
