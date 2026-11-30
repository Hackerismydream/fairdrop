package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface PostRepository {
    record NewPost(
            long dropId,
            Long parentId,
            long authorId,
            String content,
            String clientId,
            String policy,
            String reason,
            String ruleVersion,
            RuleEngine.Result rule,
            LocalDateTime now) {}

    record Created(Post post, boolean fresh) {}

    record Filter(
            Long dropId,
            Long parentId,
            Long authorId,
            String kind,
            List<String> statuses,
            String autoStage,
            String decidedBy,
            LocalDateTime from,
            LocalDateTime to) {}

    record Page<T>(List<T> items, long total) {}

    record Dispatch(long id, int dispatchCount, LocalDateTime nextDispatchAt) {}

    Optional<Post> get(long id);

    Optional<Post> existing(long author, String clientId);

    long countSince(long author, LocalDateTime since);

    Created insert(NewPost input);

    Page<Post> list(Filter filter, int size, long offset, boolean ascending);

    List<Dispatch> due(LocalDateTime now, int limit);

    void dispatched(Dispatch observed, LocalDateTime now, LocalDateTime retry);

    boolean defer(long id, int attempt, LocalDateTime when);

    boolean redispatch(long id, LocalDateTime now);

    boolean claim(long id, int seen, int max, LocalDateTime now, LocalDateTime expired);

    boolean conclude(long id, ModerationChain.Outcome outcome, LocalDateTime now);

    boolean judge(long id, PostStatus expected, String decision, LocalDateTime now);

    boolean hasPosts();

    long queuedBetween(LocalDateTime from, LocalDateTime to);
}
