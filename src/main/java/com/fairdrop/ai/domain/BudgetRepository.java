package com.fairdrop.ai.domain;

import java.time.LocalDate;

public interface BudgetRepository {
    record Balance(int callsUsed, long costMicroYuan) {
        public String denialAfterFailedReserve(int callCap) {
            return callsUsed >= callCap ? "DAILY_CALLS" : "DAILY_COST";
        }
    }

    /** 建立当天的零余额行，调用方应先独立提交，再尝试预留。 */
    void ensureDay(LlmFeature feature, LocalDate day);

    String tryReserve(LlmFeature feature, LocalDate day, long reserve, int callCap, long costCap);

    void settle(LlmFeature feature, LocalDate day, long reserve, long actual);

    Balance balance(LlmFeature feature, LocalDate day);
}
