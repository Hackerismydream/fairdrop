package com.fairdrop.cs.domain;

import java.time.LocalDateTime;

public record CsMessage(
        int turnNo,
        String role,
        String content,
        String result,
        String errorCode,
        String tools,
        LocalDateTime createdAt) {}
