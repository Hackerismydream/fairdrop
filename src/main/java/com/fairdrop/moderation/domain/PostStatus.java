package com.fairdrop.moderation.domain;

public enum PostStatus {
    QUEUED_HIDDEN,
    QUEUED_VISIBLE,
    IN_REVIEW,
    VISIBLE,
    REMOVED;

    public boolean queued() {
        return this == QUEUED_HIDDEN || this == QUEUED_VISIBLE;
    }

    public boolean visible() {
        return this == QUEUED_VISIBLE || this == VISIBLE;
    }

    public String mine() {
        return visible() ? "PUBLISHED" : this == REMOVED ? "REJECTED" : "REVIEWING";
    }

    public boolean permits(PostStatus next) {
        return next != this
                && (next == VISIBLE || next == REMOVED || (queued() && next == IN_REVIEW));
    }
}
