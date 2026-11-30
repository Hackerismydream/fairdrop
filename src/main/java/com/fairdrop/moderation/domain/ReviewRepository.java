package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface ReviewRepository {
    void open(Post post, String reason, Set<Long> candidates, LocalDateTime now);

    void finish(Post post, String decision, List<String> labels, long admin, LocalDateTime now);

    List<Set<Long>> candidates(LocalDateTime from, LocalDateTime to);

    PostRepository.Page<PostReview> page(ReviewStatus status, int size, long offset);

    List<PostReview> decisions(LocalDateTime from, LocalDateTime to);
}
