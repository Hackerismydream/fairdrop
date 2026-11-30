package com.fairdrop.moderation.domain;

public enum ReviewStatus {
    OPEN,
    DONE;

    public boolean permits(ReviewStatus next) {
        return this == OPEN && next == DONE;
    }
}
