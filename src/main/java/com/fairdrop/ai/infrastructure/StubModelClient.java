package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.domain.ModelClient;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

@Component
@Profile("test")
@ConditionalOnProperty(name = "fairdrop.ai.provider", havingValue = "stub")
public class StubModelClient implements ModelClient {
    private final Queue<Supplier<Reply>> replies = new ConcurrentLinkedQueue<>();

    public void enqueue(Supplier<Reply> reply) {
        replies.add(reply);
    }

    @Override
    public Reply complete(String tag, List<Message> messages, int maxTokens, Duration timeout) {
        var reply = replies.poll();
        if (reply == null) throw new IllegalStateException("测试桩未配置下一次响应");
        return reply.get();
    }
}
