package com.fairdrop.support;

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

    private static final URI API = URI.create("http://127.0.0.1:8474");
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

    private static void call(String method, String path, String json) {
        HttpRequest.Builder b = HttpRequest.newBuilder(API.resolve(path)).timeout(Duration.ofSeconds(5));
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
        } catch (IOException e) {
            throw new IllegalStateException("连不上 Toxiproxy（docker compose 起了吗？）", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
