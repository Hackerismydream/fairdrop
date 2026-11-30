package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.domain.BudgetRepository;
import com.fairdrop.ai.domain.LlmFeature;

import org.springframework.stereotype.Repository;

import java.time.LocalDate;

@Repository
public class MybatisBudgetRepository implements BudgetRepository {
    private final BudgetMapper mapper;

    public MybatisBudgetRepository(BudgetMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void ensureDay(LlmFeature feature, LocalDate day) {
        mapper.ensure(feature, day);
    }

    @Override
    public String tryReserve(
            LlmFeature feature, LocalDate day, long reserve, int callCap, long costCap) {
        if (mapper.reserve(feature, day, reserve, callCap, costCap) == 1) return null;
        return balance(feature, day).denialAfterFailedReserve(callCap);
    }

    @Override
    public void settle(LlmFeature feature, LocalDate day, long reserve, long actual) {
        if (mapper.settle(feature, day, reserve, actual) != 1)
            throw new IllegalStateException("没有预留预算行");
    }

    @Override
    public Balance balance(LlmFeature feature, LocalDate day) {
        Balance found = mapper.balance(feature, day);
        return found == null ? new Balance(0, 0) : found;
    }
}
