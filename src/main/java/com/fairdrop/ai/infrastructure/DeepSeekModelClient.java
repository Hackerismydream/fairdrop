package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.application.Usage;
import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.*;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLHandshakeException;

@Component
@ConditionalOnProperty(name = "fairdrop.ai.provider", havingValue = "deepseek")
public class DeepSeekModelClient implements ModelClient {
    private final AiProperties.DeepSeek config;
    private final HttpClient http;
    private final ObjectMapper json;
    private final Clock clock;

    public DeepSeekModelClient(AiProperties properties, ObjectMapper json, Clock clock) {
        config = properties.deepseek();
        this.json = json;
        this.clock = clock;
        http = HttpClient.newBuilder().connectTimeout(config.connectTimeout()).build();
    }

    @Override
    public Reply complete(
            String promptTag, List<Message> messages, int maxTokens, Duration timeout) {
        var body =
                Map.of(
                        "model",
                        config.model(),
                        "max_tokens",
                        maxTokens,
                        "temperature",
                        0,
                        "thinking",
                        Map.of("type", "disabled"),
                        "messages",
                        messages,
                        "response_format",
                        Map.of("type", "json_object"));
        String requestBody;
        try {
            requestBody = json.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("请求编码失败");
        }
        var builder =
                HttpRequest.newBuilder(
                                URI.create(
                                        config.baseUrl().toString().replaceFirst("/$", "")
                                                + "/chat/completions"))
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(requestBody));
        try {
            builder.header("Authorization", "Bearer " + config.apiKey());
            if (config.promptHeader()) builder.header("X-Fairdrop-Prompt", promptTag);
        } catch (IllegalArgumentException invalidHeader) {
            // JDK 的原始异常含完整请求头，不能保留异常链。
            throw new IllegalArgumentException("模型请求头无效");
        }
        var headers = new AtomicReference<HttpResponse.ResponseInfo>();
        var future =
                http.sendAsync(
                        builder.build(),
                        info -> {
                            headers.set(info);
                            return HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
                        });
        try {
            // 响应头先到而正文挂住，同样占用本次请求的期限。
            var response = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return decode(response);
        } catch (TimeoutException ex) {
            future.cancel(true);
            return failure(AttemptOutcome.TIMEOUT);
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return failure(AttemptOutcome.TIMEOUT);
        } catch (ExecutionException ex) {
            var received = headers.get();
            if (received != null) return statusReply(received.statusCode(), received.headers());
            return failure(beforeHeadersFailure(ex.getCause()));
        }
    }

    static AttemptOutcome beforeHeadersFailure(Throwable cause) {
        for (Throwable error = cause; error != null; error = error.getCause()) {
            if (error instanceof HttpConnectTimeoutException
                    || error instanceof ConnectException
                    || error instanceof UnknownHostException
                    || error instanceof UnresolvedAddressException
                    || error instanceof SSLHandshakeException) {
                return AttemptOutcome.CONNECT;
            }
        }
        // 请求可能已送达，按超时结算。只有确认未建立连接才退款。
        return AttemptOutcome.TIMEOUT;
    }

    private Reply decode(HttpResponse<String> response) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            try {
                JsonNode doc = json.readTree(response.body());
                if (doc == null) return new Reply(AttemptOutcome.OK, null, null, null);
                JsonNode content = doc.at("/choices/0/message/content");
                JsonNode u = doc.path("usage");
                Usage usage = decodeUsage(u);
                return new Reply(AttemptOutcome.OK, content.textValue(), usage, null);
            } catch (JsonProcessingException malformed) {
                return new Reply(AttemptOutcome.OK, null, null, null);
            }
        }
        return statusReply(status, response.headers());
    }

    private static Usage decodeUsage(JsonNode u) {
        if (!u.isObject()) return null;
        Integer miss = tokens(u, "prompt_cache_miss_tokens");
        Integer hit = tokens(u, "prompt_cache_hit_tokens");
        Integer total = tokens(u, "prompt_tokens");
        Integer output = tokens(u, "completion_tokens");
        if (miss == null && hit == null && total != null) {
            return new Usage(total, null, null, output, true);
        }
        return new Usage(miss, hit, null, output);
    }

    private Reply statusReply(int status, HttpHeaders headers) {
        if (status >= 200 && status < 300) return new Reply(AttemptOutcome.OK, null, null, null);
        AttemptOutcome outcome =
                switch (status) {
                    case 400 -> AttemptOutcome.HTTP_400;
                    case 401 -> AttemptOutcome.HTTP_401;
                    case 402 -> AttemptOutcome.HTTP_402;
                    case 403 -> AttemptOutcome.HTTP_403;
                    case 422 -> AttemptOutcome.HTTP_422;
                    case 429 -> AttemptOutcome.HTTP_429;
                    default -> {
                        if (status >= 500 && status < 600) yield AttemptOutcome.HTTP_5XX;
                        if (status >= 400 && status < 500) yield AttemptOutcome.HTTP_4XX;
                        yield AttemptOutcome.HTTP_OTHER;
                    }
                };
        Duration delay =
                status == 429
                        ? headers.firstValue("Retry-After").map(this::retryAfter).orElse(null)
                        : null;
        return new Reply(outcome, null, null, delay);
    }

    private Duration retryAfter(String header) {
        Duration delay;
        try {
            delay = Duration.ofSeconds(Long.parseLong(header));
        } catch (NumberFormatException dateHeader) {
            try {
                var when = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME);
                delay = Duration.between(clock.instant(), when.toInstant());
            } catch (DateTimeParseException invalid) {
                return null;
            }
        }
        if (delay.isNegative()) return Duration.ZERO;
        return delay.compareTo(Duration.ofSeconds(2)) > 0 ? Duration.ofSeconds(2) : delay;
    }

    private static Integer tokens(JsonNode usage, String key) {
        JsonNode token = usage.path(key);
        return token.isIntegralNumber() && token.canConvertToInt() && token.intValue() >= 0
                ? token.intValue()
                : null;
    }

    private Reply failure(AttemptOutcome outcome) {
        return new Reply(outcome, null, null, null);
    }
}
