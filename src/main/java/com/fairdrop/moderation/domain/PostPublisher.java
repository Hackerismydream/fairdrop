package com.fairdrop.moderation.domain;

import java.util.concurrent.CompletableFuture;

public interface PostPublisher {
    /** 截止时间使用 System.nanoTime；取得通道后仍须在写消息前检查。 */
    CompletableFuture<Boolean> send(long postId, int dispatchCount, long deadlineNanos);
}
