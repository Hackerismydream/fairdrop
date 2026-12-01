package com.fairdrop.announcement.domain;

import com.baomidou.mybatisplus.annotation.*;

import java.time.LocalDateTime;

@TableName("fd_drop_announcement")
public class Announcement {
    public enum Status {
        DRAFT,
        PUBLISHED;

        public void requireTransition(Status target) {
            if (!(this == DRAFT && target == PUBLISHED))
                throw new IllegalStateException("非法状态迁移 " + this + " → " + target);
        }
    }

    @TableId(type = IdType.AUTO)
    public Long id;

    public Long dropId;
    public int version;
    public String title;
    public String body;
    public String bodySha256;
    public Status status;
    public long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime publishedAt;
    public String anchorJson;
    public String overrideRecordJson;
}
