package com.fairdrop.moderation.domain;

import java.util.List;

public interface PostJudge {
    record Request(String postId, int attempt, String kind, String content, String evalRunId) {}

    record Result(
            String status,
            String verdict,
            List<String> categories,
            List<String> evasion,
            Long id,
            String promptVersion,
            int attempts,
            Integer latencyMs,
            Long costMicroYuan,
            boolean reused) {
        public static Result unavailable(String status) {
            return new Result(status, null, List.of(), List.of(), null, null, 0, null, null, false);
        }
    }

    Result judge(Request request);
}
