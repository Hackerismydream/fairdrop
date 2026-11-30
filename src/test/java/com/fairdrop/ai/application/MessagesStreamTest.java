package com.fairdrop.ai.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.ai.domain.Usage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;

class MessagesStreamTest {
    final ObjectMapper json = new ObjectMapper();
    final List<JsonNode> output = new ArrayList<>();
    final MessagesStream stream =
            new MessagesStream(
                    json,
                    new SseEmitter() {
                        @Override
                        public void send(SseEventBuilder frame) {
                            frame.build().stream()
                                    .map(DataWithMediaType::getData)
                                    .filter(JsonNode.class::isInstance)
                                    .map(JsonNode.class::cast)
                                    .forEach(output::add);
                        }
                    },
                    "stub");

    void send(String event) throws Exception {
        stream.accept(json.readTree(event));
    }

    void start() throws Exception {
        send(
                "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":7,\"output_tokens\":1}}}");
    }

    void block(int n, String kind) throws Exception {
        send(
                "{\"type\":\"content_block_start\",\"index\":"
                        + n
                        + ",\"content_block\":{\"type\":\""
                        + kind
                        + "\"}}");
    }

    void stop(int n) throws Exception {
        send("{\"type\":\"content_block_stop\",\"index\":" + n + "}");
    }

    void finish(String reason) throws Exception {
        send(
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\""
                        + reason
                        + "\"},\"usage\":{\"cache_read_input_tokens\":11,\"output_tokens\":5}}");
    }

    private void verifyFrames() {
        assertThat(output.get(0).path("type").asText()).isEqualTo("message_start");
        boolean block = false, delta = false;
        int index = -1;
        for (var e : output.subList(1, output.size() - 1)) {
            switch (e.path("type").asText()) {
                case "content_block_start" -> {
                    assertThat(block || delta).isFalse();
                    block = true;
                    assertThat(e.path("index").intValue()).isEqualTo(++index);
                }
                case "content_block_delta" -> {
                    assertThat(block).isTrue();
                    assertThat(e.path("index").intValue()).isEqualTo(index);
                }
                case "content_block_stop" -> {
                    assertThat(block).isTrue();
                    block = false;
                    assertThat(e.path("index").intValue()).isEqualTo(index);
                }
                case "message_delta" -> {
                    assertThat(block || delta).isFalse();
                    delta = true;
                }
                default -> throw new AssertionError("unexpected frame " + e);
            }
        }
        assertThat(delta).isTrue();
        assertThat(output.get(output.size() - 1).path("type").asText()).isEqualTo("message_stop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "thinking", "betweenTools", "afterDelta", "error"})
    void interruptedMessagesAlwaysHaveCompleteBlocks(String cut) throws Exception {
        start();
        block(0, "text");
        if (!cut.equals("text") && !cut.equals("error")) {
            stop(0);
            if (cut.equals("thinking")) block(1, "thinking");
            else {
                block(1, "tool_use");
                stop(1);
                if (cut.equals("afterDelta")) finish("tool_use");
            }
        }
        stream.terminal("回答中断了，请再发一次");
        verifyFrames();
        var body = output.toString();
        assertThat(body.contains("tool_use")).isEqualTo(cut.equals("afterDelta"));
        assertThat(body.contains("回答中断了")).isEqualTo(!cut.equals("afterDelta"));
        assertThat(body).doesNotContain("thinking");
    }

    @Test
    void usageKeepsIndependentNullableBucketsAndLastReportedValues() throws Exception {
        start();
        block(0, "thinking");
        assertThat(output).isEmpty();
        stop(0);
        block(1, "tool_use");
        stop(1);
        assertThat(output.toString()).doesNotContain("tool_use");
        finish("tool_use");
        send("{\"type\":\"message_stop\"}");
        stream.terminal("失败");
        verifyFrames();
        assertThat(output.toString()).contains("thinking", "tool_use").doesNotContain("失败");
        assertThat(stream.usage()).isEqualTo(new Usage(7, 11, null, 5));
    }
}
