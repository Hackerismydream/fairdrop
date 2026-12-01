package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.Usage;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;

/** Hold unsigned thinking and uncommitted tool calls until their framing is complete. */
final class MessagesStream {
    private final ObjectMapper json;
    private final SseEmitter emitter;
    private final String model;
    private JsonNode start;
    private List<JsonNode> held = new ArrayList<>();
    private boolean receivedEvent, thinking, tools, started, delta, textOpen, stopped;
    private int index = -1;
    private final Map<String, Integer> counts = new HashMap<>();

    MessagesStream(ObjectMapper json, SseEmitter emitter, String model) {
        this.json = json;
        this.emitter = emitter;
        this.model = model;
    }

    boolean started() {
        return started;
    }

    boolean receivedEvent() {
        return receivedEvent;
    }

    Usage usage() {
        return new Usage(
                counts.get("input_tokens"),
                counts.get("cache_read_input_tokens"),
                counts.get("cache_creation_input_tokens"),
                counts.get("output_tokens"));
    }

    void accept(JsonNode e) throws IOException {
        receivedEvent = true;
        String type = e.path("type").asText();
        switch (type) {
            case "ping" -> {
                return;
            }
            case "message_start" -> {
                start = e;
                readUsage(e.at("/message/usage"));
                return;
            }
            case "content_block_start" -> {
                String kind = e.at("/content_block/type").asText();
                if (kind.equals("tool_use")) tools = true;
                if (kind.equals("thinking")) thinking = true;
            }
            case "message_delta" -> {
                readUsage(e.path("usage"));
                drain();
                emit(e);
                delta = true;
                return;
            }
            case "message_stop" -> {
                if (!delta) throw new IOException("缺少结束原因");
                stopped = true;
                return;
            }
            default -> {}
        }
        if (thinking || tools) {
            held.add(e);
            if (type.equals("content_block_stop") && thinking) {
                thinking = false;
                if (!tools) drain();
            }
        } else emit(e);
    }

    private void readUsage(JsonNode usage) {
        for (var f :
                List.of(
                        "input_tokens",
                        "cache_read_input_tokens",
                        "cache_creation_input_tokens",
                        "output_tokens"))
            if (usage.path(f).isIntegralNumber()) counts.put(f, usage.get(f).intValue());
    }

    private void drain() throws IOException {
        for (var event : held) emit(event);
        held.clear();
    }

    private void wire(JsonNode e) throws IOException {
        emitter.send(
                SseEmitter.event()
                        .name(e.path("type").asText())
                        .data(e, org.springframework.http.MediaType.APPLICATION_JSON));
    }

    private void emit(JsonNode e) throws IOException {
        if (!started) {
            if (start == null) throw new IOException("缺少消息头");
            wire(start);
            started = true;
        }
        String type = e.path("type").asText();
        if (type.equals("content_block_start")) {
            index = e.path("index").asInt();
            textOpen = e.at("/content_block/type").asText().equals("text");
        }
        if (type.equals("content_block_stop")) textOpen = false;
        wire(e);
    }

    void terminal(String fallback) throws IOException {
        if (!started) {
            ObjectNode message =
                    json.createObjectNode()
                            .put("id", "msg_fairdrop")
                            .put("type", "message")
                            .put("role", "assistant")
                            .put("model", model);
            message.putArray("content");
            message.putNull("stop_reason");
            message.putNull("stop_sequence");
            message.putObject("usage").put("input_tokens", 0).put("output_tokens", 0);
            start = json.createObjectNode().put("type", "message_start").set("message", message);
        }
        if (!delta) {
            if (textOpen) emit(event("content_block_stop", index));
            var block = event("content_block_start", index + 1);
            block.putObject("content_block").put("type", "text").put("text", "");
            emit(block);
            var chunk = event("content_block_delta", index);
            chunk.putObject("delta").put("type", "text_delta").put("text", fallback);
            emit(chunk);
            emit(event("content_block_stop", index));
            var end = json.createObjectNode().put("type", "message_delta");
            end.putObject("delta").put("stop_reason", "end_turn").putNull("stop_sequence");
            end.putObject("usage").put("output_tokens", 0);
            emit(end);
        }
        emit(json.createObjectNode().put("type", "message_stop"));
        emitter.complete();
    }

    private ObjectNode event(String type, int i) {
        return json.createObjectNode().put("type", type).put("index", i);
    }
}
