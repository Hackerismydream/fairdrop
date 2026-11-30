package com.fairdrop.moderation.domain;

import java.util.List;

public class ModerationChain {
    public record Outcome(
            String outcome,
            String stage,
            String reason,
            Boolean keywordHit,
            PostJudge.Result model) {}

    public static final class Context {
        final String verdict;
        final boolean keyword;
        final PostJudge judge;
        final PostJudge.Request request;
        PostJudge.Result model;
        Boolean hit;

        Context(String verdict, boolean keyword, PostJudge judge, PostJudge.Request request) {
            this.verdict = verdict;
            this.keyword = keyword;
            this.judge = judge;
            this.request = request;
        }

        Outcome done(String outcome, String stage, String reason) {
            return new Outcome(outcome, stage, reason, hit, model);
        }
    }

    private static final List<ModerationStage> STAGES =
            List.of(new RuleStage(), new ModelStage(), new KeywordStage(), new HumanStage());

    public Outcome run(
            String verdict, boolean keyword, PostJudge judge, PostJudge.Request request) {
        var context = new Context(verdict, keyword, judge, request);
        for (var stage : STAGES) {
            var outcome = stage.decide(context);
            if (outcome != null) return outcome;
        }
        throw new IllegalStateException("缺少人审阶段");
    }
}
