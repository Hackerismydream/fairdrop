package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import com.baomidou.mybatisplus.annotation.TableName;
@TableName("fd_scalper_link")
public record ScalperLink(long id,long userId,long postId,String signal,String phoneMasked,LocalDateTime postCreatedAt) {}
