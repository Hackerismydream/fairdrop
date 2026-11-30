package com.fairdrop.moderation.domain;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("fd_post")
public record Post(
        long id,
        long dropId,
        Long parentId,
        String kind,
        long authorId,
        String content,
        String clientRequestId,
        String publishPolicy,
        String policyReason,
        PostStatus status,
        String ruleVersion,
        String ruleVerdict,
        String ruleHits,
        int modelAttempt,
        LocalDateTime modelClaimedAt,
        String modelStatus,
        String modelVerdict,
        String modelLabels,
        Long aiCallId,
        String promptVersion,
        Boolean keywordHit,
        String autoOutcome,
        String autoStage,
        LocalDateTime autoAt,
        String finalVerdict,
        String decidedBy,
        LocalDateTime decidedAt,
        LocalDateTime nextDispatchAt,
        int dispatchCount,
        LocalDateTime createdAt) {}
