package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface LinkRepository {
    void add(Post post, Map<String, Long> phones, LocalDateTime now);

    void delete(long postId);

    List<ScalperLink> since(LocalDateTime start);

    List<ScalperLink> forUsers(Collection<Long> users);
}
