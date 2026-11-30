package com.fairdrop.moderation.domain;

final class KeywordStage implements ModerationStage {
    public ModerationChain.Outcome decide(ModerationChain.Context c) {
        if (c.model.status().equals("OK")) return null;
        c.hit = c.keyword || c.verdict.equals("SUSPECT");
        return c.hit ? null : c.done("PASS", "KEYWORD", null);
    }
}
