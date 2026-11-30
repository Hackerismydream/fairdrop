package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.TableName;
@TableName("fd_scalper_lead")
public record ScalperLead(long id,long dropId,long userId,LeadStatus status,long evidenceLinkId,Long reviewedLinkId,
                          String exclusionReason,Long reviewerId,String note,LocalDateTime decidedAt) {}
