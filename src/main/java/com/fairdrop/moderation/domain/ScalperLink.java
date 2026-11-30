package com.fairdrop.moderation.domain;

import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("fd_scalper_link")
public record ScalperLink(
        long id,
        long userId,
        long postId,
        String signal,
        String phoneMasked,
        LocalDateTime postCreatedAt) {}
