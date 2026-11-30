package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.TableName;
@TableName("fd_post_review")
public record PostReview(long id,long postId,String reason,ReviewStatus status,String fromStatus,String candidateUserIds,
                         String decision,String labels,Long reviewerId,LocalDateTime createdAt,LocalDateTime decidedAt) {}
