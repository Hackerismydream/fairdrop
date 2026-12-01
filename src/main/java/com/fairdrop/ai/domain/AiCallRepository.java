package com.fairdrop.ai.domain;

import java.time.LocalDateTime;
import java.util.List;

public interface AiCallRepository {
    record Filter(
            LlmFeature feature,
            LlmStatus status,
            String refType,
            String refKey,
            String evalRunId,
            String promptId,
            LocalDateTime from,
            LocalDateTime to) {}

    void insert(AiCall call);

    AiCall byKey(String key);

    AiCall byId(long id);

    void account(long id, TokenUsage usage, SettlementRule.Charge charge);

    void finish(AiCall call);

    void abandon(Long id, LocalDateTime before, LocalDateTime now);

    long count(Filter filter);

    List<AiCall> page(Filter filter, long offset, int size);

    List<AiCall> forSummary(Filter filter);

    boolean hasTerminalError(String callKeyPrefix, List<String> errorCodes);
}
