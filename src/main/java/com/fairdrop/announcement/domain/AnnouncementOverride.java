package com.fairdrop.announcement.domain;

import com.baomidou.mybatisplus.annotation.*;

import java.time.LocalDateTime;

@TableName("fd_announcement_override")
public class AnnouncementOverride {
    public enum Status {
        REQUESTED,
        APPROVED;

        public void requireTransition(Status target) {
            if (!(this == REQUESTED && target == APPROVED))
                throw new IllegalStateException("非法状态迁移 " + this + " → " + target);
        }
    }

    @TableId(type = IdType.AUTO)
    public Long id;

    public long checkId;
    public long announcementId;
    public long dropId;
    public Status status;
    public String reason;
    public long requestedBy;
    public Long approvedBy;
    public LocalDateTime requestedAt;
    public LocalDateTime approvedAt;
}
