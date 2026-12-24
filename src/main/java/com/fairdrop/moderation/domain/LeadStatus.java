package com.fairdrop.moderation.domain;

public enum LeadStatus {
    PENDING,
    DISMISSED,
    EXCLUDED,
    WITHDRAWN,
    LATE;

    public boolean permits(LeadStatus next) {
        return switch (this) {
            case PENDING -> next == EXCLUDED || next == DISMISSED || next == WITHDRAWN;
            case EXCLUDED -> next == DISMISSED || next == PENDING || next == WITHDRAWN;
            case DISMISSED -> next == EXCLUDED || next == PENDING;
            case WITHDRAWN -> next == PENDING;
            case LATE -> false;
        };
    }
}
