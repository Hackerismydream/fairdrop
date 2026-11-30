package com.fairdrop.moderation.domain;

final class RuleStage implements ModerationStage {
    public ModerationChain.Outcome decide(ModerationChain.Context c) {
        return c.verdict.equals("BLOCK") ? c.done("BLOCK", "RULE", null) : null;
    }
}
