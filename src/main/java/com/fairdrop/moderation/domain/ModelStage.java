package com.fairdrop.moderation.domain;

final class ModelStage implements ModerationStage {
    public ModerationChain.Outcome decide(ModerationChain.Context c) {
        c.model =
                c.request.attempt() == 0
                        ? PostJudge.Result.unavailable("ATTEMPTS_EXHAUSTED")
                        : c.judge.judge(c.request);
        if (c.model.status().equals("IN_FLIGHT")) return c.done("DEFERRED", "MODEL", null);
        if (!c.model.status().equals("OK")) return null;
        return switch (c.model.verdict()) {
            case "NORMAL" -> c.done("PASS", "MODEL", null);
            case "SCALPER" -> c.done("BLOCK", "MODEL", null);
            case "UNSURE" -> null;
            default -> throw new IllegalStateException("未知模型结论");
        };
    }
}
