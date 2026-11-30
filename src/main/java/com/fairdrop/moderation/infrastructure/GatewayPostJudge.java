package com.fairdrop.moderation.infrastructure;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.ai.domain.LlmStatus;
import com.fairdrop.moderation.domain.PostJudge;
import com.fasterxml.jackson.databind.JsonNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class GatewayPostJudge implements PostJudge {
    private static final Logger log = LoggerFactory.getLogger(GatewayPostJudge.class);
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
        if (result.status() == LlmStatus.ABANDONED
                || (result.reused()
                        && result.status().terminal()
                        && result.status() != LlmStatus.OK)) {
            log.warn("审核网关返回异常终态，帖子 {} 状态 {}", r.postId(), result.status());
        }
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
