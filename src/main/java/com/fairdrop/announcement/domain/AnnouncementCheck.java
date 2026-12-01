package com.fairdrop.announcement.domain;

import com.baomidou.mybatisplus.annotation.*;

import java.time.LocalDateTime;

@TableName("fd_announcement_check")
public class AnnouncementCheck {
    public enum Status {
        RUNNING,
        DONE,
        ABORTED;

        public void requireTransition(Status target) {
            if (!(this == RUNNING && (target == DONE || target == ABORTED)))
                throw new IllegalStateException("非法状态迁移 " + this + " → " + target);
        }
    }

    @TableId(type = IdType.AUTO)
    public Long id;

    public long announcementId;
    public long dropId;
    public int attempt;
    public Status status;
    public String configHash;
    public String configSnapshot;
    public VerdictPolicy.Verdict verdict;
    public String reasonCode;
    public String fields;
    public Long aiCallId;
    public String promptVersion;
    public long requestedBy;
    public LocalDateTime startedAt;
    public LocalDateTime finishedAt;
}
