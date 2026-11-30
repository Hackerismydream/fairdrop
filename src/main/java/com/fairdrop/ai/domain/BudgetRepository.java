package com.fairdrop.ai.domain;

import java.time.LocalDate;

public interface BudgetRepository {
    record Balance(int callsUsed, long costMicroYuan) {
        public String denialAfterFailedReserve(int callCap) {
            return callsUsed >= callCap ? "DAILY_CALLS" : "DAILY_COST";
        }
    }

    String tryReserve(LlmFeature feature, LocalDate day, long reserve, int callCap, long costCap);

    void settle(LlmFeature feature, LocalDate day, long reserve, long actual);

    Balance balance(LlmFeature feature, LocalDate day);
}
