package com.fairdrop.ai.infrastructure;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fairdrop.ai.domain.*;

import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class MybatisAiCallRepository implements AiCallRepository {
    private final AiCallMapper mapper;

    public MybatisAiCallRepository(AiCallMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void insert(AiCall call) {
        mapper.insert(call);
    }

    @Override
    public AiCall byKey(String key) {
        return mapper.selectOne(new QueryWrapper<AiCall>().eq("call_key", key));
    }

    @Override
    public AiCall byId(long id) {
        return mapper.selectById(id);
    }

    @Override
    public void account(long id, TokenUsage usage, SettlementRule.Charge charge) {
        if (mapper.account(id, usage, charge.recorded(), charge.estimated()) != 1)
            throw new IllegalStateException("调用已结束，无法结账");
    }

    @Override
    public void finish(AiCall call) {
        mapper.finish(call);
    }

    @Override
    public void abandon(Long id, LocalDateTime before, LocalDateTime now) {
        mapper.update(
                null,
                new UpdateWrapper<AiCall>()
                        .eq(id != null, "id", id)
                        .eq("status", "PENDING")
                        .lt("started_at", before)
                        .set("status", "ABANDONED")
                        .set("error_code", "STALE_PENDING")
                        .set("cost_estimated", true)
                        .set("finished_at", now));
    }

    private QueryWrapper<AiCall> where(Filter f) {
        return new QueryWrapper<AiCall>()
                .eq(f.feature() != null, "feature", f.feature())
                .eq(f.status() != null, "status", f.status())
                .eq(f.refType() != null, "ref_type", f.refType())
                .eq(f.refKey() != null, "ref_key", f.refKey())
                .eq(f.promptId() != null, "prompt_id", f.promptId())
                .eq(f.evalRunId() != null, "eval_run_id", f.evalRunId())
                .ge(f.from() != null, "started_at", f.from())
                .lt(f.to() != null, "started_at", f.to());
    }

    @Override
    public long count(Filter filter) {
        return mapper.selectCount(where(filter));
    }

    @Override
    public List<AiCall> page(Filter filter, long offset, int size) {
        return mapper.selectList(
                where(filter)
                        .select(
                                AiCall.class,
                                field ->
                                        !List.of("output_summary", "input_sha256", "prompt_sha256")
                                                .contains(field.getColumn()))
                        .orderByDesc("id")
                        .last("LIMIT " + size + " OFFSET " + offset));
    }

    @Override
    public List<AiCall> forSummary(Filter filter) {
        return mapper.selectList(
                where(filter)
                        .select(
                                "prompt_id",
                                "prompt_version",
                                "status",
                                "latency_ms",
                                "cost_micro_yuan",
                                "uncached_input_tokens",
                                "cache_read_tokens",
                                "cache_write_tokens",
                                "output_tokens"));
    }

    @Override
    public boolean hasTerminalError(String callKeyPrefix, List<String> errorCodes) {
        return mapper.exists(
                new QueryWrapper<AiCall>()
                        .likeRight("call_key", callKeyPrefix)
                        .notIn("status", LlmStatus.PENDING, LlmStatus.IN_FLIGHT)
                        .in("error_code", errorCodes));
    }
}
