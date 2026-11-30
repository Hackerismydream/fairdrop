package com.fairdrop.draw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
class DrandBeacon implements BeaconSource {
    private static final Logger log = LoggerFactory.getLogger(DrandBeacon.class);
    private final DrandProperties properties;
    private final Chain chain;
    private final Clock clock;
    private final ObjectMapper json;
    private final HttpClient client;

    private record Retry(Duration delay, Instant until) {}

    // 每个适配器绑定一条链。轮次退避与整链退避都从本次失败结束时起算。
    private final Map<Long, Retry> retries = new HashMap<>();
    private Retry chainRetry;

    DrandBeacon(DrandProperties properties, Clock clock, ObjectMapper json) {
        this.properties = properties;
        this.clock = clock;
        this.json = json;
        chain =
                new Chain(
                        "drand", properties.chainHash(), properties.genesis(), properties.period());
        client = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    }

    public Chain chain() {
        return chain;
    }

    public Optional<Value> read(Chain promised, long round) {
        return attempt(promised, round).value();
    }

    @Override
    public synchronized Attempt attempt(Chain promised, long round) {
        Instant now = clock.instant();
        if (!chain.equals(promised)
                || now.isBefore(chain.time(round))
                || waiting(chainRetry, now)
                || waiting(retries.get(round), now)) return new Attempt(Optional.empty(), false);
        var failures = new ArrayList<String>();
        for (URI base : properties.baseUrls()) {
            var uri =
                    URI.create(
                            base.toString().replaceFirst("/$", "")
                                    + "/"
                                    + chain.chainHash()
                                    + "/public/"
                                    + round);
            var request =
                    HttpRequest.newBuilder(uri).timeout(properties.readTimeout()).GET().build();
            try {
                var response = fetch(request);
                if (response.statusCode() != 200) {
                    failures.add(base + " HTTP " + response.statusCode());
                    continue;
                }
                Value value = decode(json.readTree(response.body()), round);
                retries.remove(round);
                chainRetry = null;
                log.info(
                        "取得 drand 第 {} 轮，中继 {}，出数后等待 {}",
                        round,
                        base,
                        Duration.between(chain.time(round), clock.instant()));
                return new Attempt(Optional.of(value), false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Attempt(Optional.empty(), false);
            } catch (IOException | IllegalArgumentException e) {
                String reason =
                        e instanceof IllegalArgumentException
                                ? e.getMessage()
                                : e.getClass().getSimpleName();
                failures.add(base + " " + reason);
                if (e instanceof IllegalArgumentException)
                    log.warn("drand 中继 {} 第 {} 轮校验失败：{}", base, round, reason);
            }
        }
        Instant failedAt = clock.instant();
        retries.put(round, next(retries.get(round), failedAt));
        chainRetry = next(chainRetry, failedAt);
        log.warn("drand 第 {} 轮全部中继失败：{}", round, failures);
        return new Attempt(Optional.empty(), true);
    }

    // 请求头和响应体都必须在预算内读完，包括中继在响应体中途停住的情况。
    private HttpResponse<byte[]> fetch(HttpRequest request)
            throws InterruptedException, IOException {
        var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return future.get(
                    properties.connectTimeout().plus(properties.readTimeout()).toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new HttpTimeoutException("中继响应超时");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) throw failure;
            throw new IOException("drand 请求失败", e.getCause());
        } finally {
            future.cancel(true);
        }
    }

    private boolean waiting(Retry retry, Instant now) {
        return retry != null && now.isBefore(retry.until());
    }

    private Retry next(Retry previous, Instant now) {
        Duration delay =
                previous == null ? properties.retryBackoff() : previous.delay().multipliedBy(2);
        if (delay.compareTo(properties.retryMaxBackoff()) > 0) delay = properties.retryMaxBackoff();
        return new Retry(delay, now.plus(delay));
    }

    private Value decode(JsonNode data, long round) {
        if (data == null
                || !data.path("round").isIntegralNumber()
                || !data.path("round").canConvertToLong()
                || data.path("round").longValue() != round)
            throw new IllegalArgumentException("轮次不符");
        String randomness = data.path("randomness").textValue();
        String signature = data.path("signature").textValue();
        if (randomness == null
                || signature == null
                || !randomness.matches("[0-9a-f]{64}")
                || !signature.matches("(?:[0-9A-Fa-f]{2})+"))
            throw new IllegalArgumentException("随机数或签名格式不符");
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(HexFormat.of().parseHex(signature));
            if (!HexFormat.of().formatHex(digest).equals(randomness))
                throw new IllegalArgumentException("签名哈希不符");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return new Value(randomness, signature);
    }
}
