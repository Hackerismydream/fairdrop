package com.fairdrop.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Toxiproxy（docker compose 里的 toxiproxy 容器）的最小客户端。它是共享的基础设施：
 * 改了什么，测试结束前一定要在 finally 里改回来。
 */
public final class Toxiproxy {

    public static final String RABBITMQ_PROXY = "rabbitmq-app";
    /** 应用连 Redis 用的代理，平时指向 redis-master；切主演练把它改到新主。 */
    public static final String REDIS_APP_PROXY = "redis-app";
    public static final String REDIS_MASTER_UPSTREAM = "redis-master:6379";
    public static final String REDIS_REPLICA_UPSTREAM = "redis-replica:6379";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static URI api() { return URI.create("http://127.0.0.1:" + DisposableTestInstance.port("proxy")); }
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    private Toxiproxy() {
    }

    /** 禁用代理：已有连接被断开，新连接被拒绝，相当于 broker 宕机。 */
    public static void disable(String proxy) {
        call("POST", "/proxies/" + proxy, "{\"enabled\":false}");
    }

    public static void enable(String proxy) {
        call("POST", "/proxies/" + proxy, "{\"enabled\":true}");
    }

    /** 给「上游 → 应用」方向加延迟：broker 发回来的确认、投递的消息都会晚到。 */
    public static void addDownstreamLatency(String proxy, String toxicName, long latencyMs) {
        call("POST", "/proxies/" + proxy + "/toxics",
                "{\"name\":\"" + toxicName + "\",\"type\":\"latency\",\"stream\":\"downstream\","
                        + "\"attributes\":{\"latency\":" + latencyMs + "}}");
    }

    /**
     * 加 timeout 毒性：数据全部扣住不转发。timeoutMs 为 0 时连接也不断开，一直扣到毒性去掉为止。
     * 对已有连接和之后新建的连接都生效：新连接 TCP 能连上，但 AMQP 握手永远等不到 broker 的回复。
     */
    public static void addTimeout(String proxy, String toxicName, long timeoutMs) {
        call("POST", "/proxies/" + proxy + "/toxics",
                "{\"name\":\"" + toxicName + "\",\"type\":\"timeout\",\"stream\":\"downstream\","
                        + "\"attributes\":{\"timeout\":" + timeoutMs + "}}");
    }

    public static void removeToxic(String proxy, String toxicName) {
        call("DELETE", "/proxies/" + proxy + "/toxics/" + toxicName, null);
    }

    /** 所有代理重新启用、毒性全部去掉。不改 upstream。 */
    public static void resetAll() {
        call("POST", "/reset", null);
    }

    /** 把代理改指到 upstream 并启用。改 upstream 会断开这个代理上已有的连接，客户端要重连。 */
    public static void pointTo(String proxy, String upstream) {
        call("POST", "/proxies/" + proxy, "{\"upstream\":\"" + upstream + "\",\"enabled\":true}");
    }

    /** 代理现在指向哪里、是否启用。 */
    public record ProxyState(String upstream, boolean enabled) {
    }

    public static ProxyState state(String proxy) {
        try {
            JsonNode node = JSON.readTree(call("GET", "/proxies/" + proxy, null));
            return new ProxyState(node.path("upstream").asText(), node.path("enabled").asBoolean());
        } catch (IOException e) {
            throw new IllegalStateException("Toxiproxy 返回的不是 JSON", e);
        }
    }

    /** redis-app 不是「启用、指向 redis-master」时改回去；本来就是的话不动它（改了会断开已有连接）。 */
    public static void restoreRedisApp() {
        ProxyState state = state(REDIS_APP_PROXY);
        if (!state.enabled() || !REDIS_MASTER_UPSTREAM.equals(state.upstream())) {
            pointTo(REDIS_APP_PROXY, REDIS_MASTER_UPSTREAM);
        }
    }

    private static String call(String method, String path, String json) {
        HttpRequest.Builder b = HttpRequest.newBuilder(api().resolve(path)).timeout(Duration.ofSeconds(5));
        if (json == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
        }
        try {
            HttpResponse<String> resp = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                throw new IllegalStateException("Toxiproxy " + method + " " + path + " 返回 " + resp.statusCode()
                        + ": " + resp.body());
            }
            return resp.body();
        } catch (IOException e) {
            throw new IllegalStateException("连不上 Toxiproxy（docker compose 起了吗？）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
