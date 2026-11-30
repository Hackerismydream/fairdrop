package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface ModerationStatistics {
    Map<String, Object> summarize(LocalDateTime from, LocalDateTime to, LocalDateTime now);

    Map<String, Long> queue();
}
