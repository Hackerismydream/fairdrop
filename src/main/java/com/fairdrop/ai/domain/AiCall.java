package com.fairdrop.ai.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("fd_ai_call")
public class AiCall {
    @TableId(type = IdType.AUTO)
    public Long id;

    public String callKey;
    public LlmFeature feature;
    public String refType;
    public String refKey;
    public String evalRunId;
    public String provider;
    public String model;
    public String promptId;
    public String promptVersion;
    public String promptSha256;
    public String inputSha256;
    public LlmStatus status = LlmStatus.PENDING;
    public String errorCode;

    /** MySQL JSON 文档；读取时再解析成调用方要的 JSON 值。 */
    public String outputSummary;

    public int attempts;
    public Integer uncachedInputTokens;
    public Integer cacheReadTokens;
    public Integer cacheWriteTokens;
    public Integer outputTokens;
    public Long costMicroYuan;
    public boolean costEstimated;
    public Integer latencyMs;
    public LocalDateTime startedAt;
    public LocalDateTime finishedAt;

    public void finish(LlmStatus target, String code, String output, LocalDateTime now) {
        if (status != LlmStatus.PENDING || !target.terminal())
            throw new IllegalStateException("调用状态不能迁移");
        status = target;
        errorCode = code;
        outputSummary = output;
        finishedAt = now;
        latencyMs = Math.toIntExact(java.time.Duration.between(startedAt, now).toMillis());
    }
}
