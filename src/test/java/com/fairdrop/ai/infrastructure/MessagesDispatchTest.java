package com.fairdrop.ai.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import java.net.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

class MessagesDispatchTest {
    @Test
    void providerAcceptedBodyThenClosedBeforeReply() throws Exception {
        var received = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/messages",
                e -> {
                    if (e.getRequestBody().readAllBytes().length == 2) received.incrementAndGet();
                    e.close();
                });
        server.start();
        var base = "http://127.0.0.1:" + server.getAddress().getPort();
        var wait = Duration.ofSeconds(2);
        var props =
                new AiProperties(
                        "deepseek",
                        null,
                        new AiProperties.DeepSeek(
                                URI.create(base), "stub", "local-test", wait, false),
                        null,
                        null,
                        null);
        var client = new DeepSeekMessagesClient(props, new ObjectMapper(), base);
        try {
            var result =
                    client.stream("{}".getBytes(), "2023-06-01", wait, wait, wait, e -> fail());
            var charge = SettlementRule.settle(result.outcome(), null, null, 55);
            System.out.println(
                    "providerBodies="
                            + received
                            + " outcome="
                            + result.outcome()
                            + " charge="
                            + charge
                            + " retryable="
                            + result.outcome().retryable());
            assertEquals(1, received.get());
            assertEquals(AttemptOutcome.TIMEOUT, result.outcome());
            assertTrue(charge.estimated());
            assertEquals(55L, charge.budget());
            server.stop(0);
            var refused =
                    client.stream("{}".getBytes(), "2023-06-01", wait, wait, wait, e -> fail());
            assertEquals(AttemptOutcome.CONNECT, refused.outcome());
            assertEquals(
                    new SettlementRule.Charge(0L, 0, false),
                    SettlementRule.settle(refused.outcome(), null, null, 55));
        } finally {
            client.stop();
            server.stop(0);
        }
    }
}
