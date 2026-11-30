package com.fairdrop.moderation.application;

import com.fairdrop.moderation.domain.*;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class PostEvalService {
    private final RuleCatalog rules;
    private final PostJudge judge;

    public PostEvalService(RuleCatalog rules, PostJudge judge) {
        this.rules = rules;
        this.judge = judge;
    }

    public record Evaluation(
            Map<String, Object> rule,
            Map<String, Object> ruleOnly,
            Map<String, Object> full,
            Set<ContactExtractor.Contact> contacts,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                    PostJudge.Result aiCall) {}

    public Evaluation evaluate(PostJudge.Request request) {
        var result = rules.get(rules.currentVersion()).evaluate(request.content());
        var chain = new ModerationChain();
        var baseline =
                chain.run(
                        result.verdict(),
                        result.keyword(),
                        r -> PostJudge.Result.unavailable("DISABLED"),
                        request);
        var full = chain.run(result.verdict(), result.keyword(), judge, request);
        return new Evaluation(
                Map.of("verdict", result.verdict(), "hits", result.hits()),
                view(baseline),
                view(full),
                result.contacts(),
                full.model());
    }

    private static Map<String, Object> view(ModerationChain.Outcome result) {
        var map = new LinkedHashMap<String, Object>();
        map.put("outcome", result.outcome());
        map.put("stage", result.stage());
        map.put("keywordHit", result.keywordHit());
        if (result.model() != null) {
            map.put("modelVerdict", result.model().verdict());
            map.put("categories", result.model().categories());
            map.put("evasion", result.model().evasion());
        }
        return map;
    }
}
