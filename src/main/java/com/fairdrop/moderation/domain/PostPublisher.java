package com.fairdrop.moderation.domain;

import java.util.concurrent.CompletableFuture;

public interface PostPublisher {
    CompletableFuture<Boolean> send(long postId, int dispatchCount);
}
