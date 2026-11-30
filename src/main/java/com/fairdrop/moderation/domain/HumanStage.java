package com.fairdrop.moderation.domain;

final class HumanStage implements ModerationStage {
    public ModerationChain.Outcome decide(ModerationChain.Context c) {
        return c.hit == null
                ? c.done("REVIEW", "MODEL", "MODEL_UNSURE")
                : c.done("REVIEW", "KEYWORD", "KEYWORD_HIT");
    }
}
