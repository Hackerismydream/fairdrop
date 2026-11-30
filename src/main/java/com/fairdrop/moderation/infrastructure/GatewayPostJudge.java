package com.fairdrop.moderation.infrastructure;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.moderation.domain.PostJudge;
import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class GatewayPostJudge implements PostJudge {
    private final LlmGateway gateway;

    public GatewayPostJudge(LlmGateway gateway) {
        this.gateway = gateway;
    }

    public Result judge(Request r) {
        boolean eval = r.evalRunId() != null;
        String key =
                (eval ? "EVAL:" + r.evalRunId() : "POST") + ":" + r.postId() + ":" + r.attempt();
        var result =
                gateway.call(
                        new LlmRequest(
                                LlmFeature.POST_MODERATION,
                                key,
                                eval ? "EVAL" : "POST",
                                r.postId(),
                                "post-moderation",
                                Map.of(
                                        "kind",
                                        r.kind().equals("POST") ? "帖子" : "评论",
                                        "content",
                                        r.content()),
                                r.evalRunId()));
        var output = result.output();
        return new Result(
                result.status().name(),
                output == null ? null : output.path("verdict").asText(),
                labels(output, "categories"),
                labels(output, "evasion"),
                result.callId(),
                result.promptVersion(),
                result.attempts(),
                result.latencyMs(),
                result.costMicroYuan(),
                result.reused());
    }

    private static List<String> labels(JsonNode output, String key) {
        var labels = new ArrayList<String>();
        if (output != null) output.path(key).forEach(v -> labels.add(v.asText()));
        return labels;
    }
}
