package com.fairdrop.ai.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fairdrop.ai.domain.AiCall;
import com.fairdrop.ai.domain.TokenUsage;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiCallMapper extends BaseMapper<AiCall> {
    @Update(
            """
            UPDATE fd_ai_call SET
                uncached_input_tokens=IF(#{u.uncachedInput} IS NULL,uncached_input_tokens,COALESCE(uncached_input_tokens,0)+#{u.uncachedInput}),
                cache_read_tokens=IF(#{u.cacheRead} IS NULL,cache_read_tokens,COALESCE(cache_read_tokens,0)+#{u.cacheRead}),
                cache_write_tokens=IF(#{u.cacheWrite} IS NULL,cache_write_tokens,COALESCE(cache_write_tokens,0)+#{u.cacheWrite}),
                output_tokens=IF(#{u.output} IS NULL,output_tokens,COALESCE(output_tokens,0)+#{u.output}),
                cost_micro_yuan=IF(attempts=0,#{cost},cost_micro_yuan+#{cost}),
                cost_estimated=(cost_estimated OR #{estimated}), attempts=attempts+1
            WHERE id=#{id} AND status='PENDING'
            """)
    int account(long id, TokenUsage u, Long cost, boolean estimated);

    @Update(
            """
            UPDATE fd_ai_call SET status=#{status},error_code=#{errorCode},output_summary=#{outputSummary},
                latency_ms=#{latencyMs},finished_at=#{finishedAt} WHERE id=#{id} AND status='PENDING'
            """)
    int finish(AiCall call);
}
