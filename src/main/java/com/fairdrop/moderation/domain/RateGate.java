package com.fairdrop.moderation.domain;

public interface RateGate {
    void awaitPermit() throws InterruptedException;

    void setRate(int perSecond);
}
