package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.databind.*;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

@Component
class DeepSeekMessagesClient implements MessagesClient {
    private final URI uri;
    private final AiProperties config;
    private final ObjectMapper json;
    private final HttpClient client;
    private final ExecutorService readers =
            Executors.newCachedThreadPool(r -> new Thread(r, "ai-cs-upstream"));

    DeepSeekMessagesClient(
            AiProperties config,
            ObjectMapper json,
            @Value("${fairdrop.ai.deepseek.messages-base-url:https://api.deepseek.com/anthropic}")
                    String base) {
        this.uri = URI.create(base.replaceAll("/+$", "") + "/v1/messages");
        this.config = config;
        this.json = json;
        this.client =
                HttpClient.newBuilder().connectTimeout(config.deepseek().connectTimeout()).build();
    }

    @Override
    public Reply stream(
            byte[] body,
            String version,
            Duration first,
            Duration idle,
            Duration remaining,
            Receiver receive) {
        if (!"deepseek".equals(config.provider()) || config.deepseek().apiKey().isBlank())
            return new Reply(AttemptOutcome.CONNECT);
        long end = System.nanoTime() + remaining.toNanos(),
                firstEnd = Math.min(end, System.nanoTime() + first.toNanos());
        var req =
                HttpRequest.newBuilder(uri)
                        .timeout(remaining)
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .header("anthropic-version", version)
                        .header("x-api-key", config.deepseek().apiKey())
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build();
        var response = client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
        boolean receivedHeaders = false;
        try {
            var headers =
                    response.get(Math.max(1, firstEnd - System.nanoTime()), TimeUnit.NANOSECONDS);
            receivedHeaders = true;
            try (var in = headers.body()) {
                if (headers.statusCode() != 200)
                    return new Reply(
                            outcome(headers.statusCode()),
                            headers.headers()
                                    .firstValue("Retry-After")
                                    .flatMap(
                                            value -> {
                                                try {
                                                    return java.util.Optional.of(
                                                            Duration.ofSeconds(
                                                                    Math.min(
                                                                            2,
                                                                            Math.max(
                                                                                    0,
                                                                                    Long.parseLong(
                                                                                            value)))));
                                                } catch (NumberFormatException e) {
                                                    return java.util.Optional.empty();
                                                }
                                            })
                                    .orElse(null));
                var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                long next = firstEnd;
                while (true) {
                    var frame = readers.submit(() -> readEvent(reader));
                    JsonNode event;
                    try {
                        event =
                                frame.get(
                                        Math.max(1, next - System.nanoTime()),
                                        TimeUnit.NANOSECONDS);
                    } finally {
                        frame.cancel(true);
                    }
                    if (event == null || event.path("type").asText().equals("error"))
                        return new Reply(AttemptOutcome.HTTP_5XX);
                    receive.accept(event);
                    if (event.path("type").asText().equals("message_stop"))
                        return new Reply(AttemptOutcome.OK);
                    next = Math.min(end, System.nanoTime() + idle.toNanos());
                }
            }
        } catch (TimeoutException e) {
            return new Reply(AttemptOutcome.TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Reply(AttemptOutcome.TIMEOUT);
        } catch (ExecutionException e) {
            return new Reply(
                    receivedHeaders
                            ? AttemptOutcome.TIMEOUT
                            : DeepSeekModelClient.beforeHeadersFailure(e.getCause()));
        } catch (Exception e) {
            return new Reply(AttemptOutcome.TIMEOUT);
        } finally {
            response.cancel(true);
        }
    }

    private JsonNode readEvent(BufferedReader r) throws IOException {
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) {
            if (line.isEmpty() && data.length() > 0) return json.readTree(data.toString());
            if (line.startsWith("data:")) data.append(line.substring(5)).append('\n');
            if (data.length() > 2_097_152) throw new IOException("模型事件过大");
        }
        return null;
    }

    private static AttemptOutcome outcome(int code) {
        return switch (code) {
            case 400 -> AttemptOutcome.HTTP_400;
            case 401 -> AttemptOutcome.HTTP_401;
            case 402 -> AttemptOutcome.HTTP_402;
            case 403 -> AttemptOutcome.HTTP_403;
            case 422 -> AttemptOutcome.HTTP_422;
            case 429 -> AttemptOutcome.HTTP_429;
            default ->
                    code >= 500
                            ? AttemptOutcome.HTTP_5XX
                            : code >= 400 ? AttemptOutcome.HTTP_4XX : AttemptOutcome.HTTP_OTHER;
        };
    }

    @PreDestroy
    void stop() {
        readers.shutdownNow();
    }
}
