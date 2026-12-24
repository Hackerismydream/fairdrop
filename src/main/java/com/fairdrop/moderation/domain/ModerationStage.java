package com.fairdrop.moderation.domain;

public interface ModerationStage {
    ModerationChain.Outcome decide(ModerationChain.Context context);
}
