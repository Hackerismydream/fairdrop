package com.fairdrop.moderation.domain;

public interface ConsumerControl {
    void apply(int concurrency, int maxPerSecond);
}
