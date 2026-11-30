package com.fairdrop.moderation.application;

import com.fairdrop.common.*;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.user.UserService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

@Service
public class PostService {
    private final PostRepository posts;
    private final RuleCatalog rules;
    private final UserService users;
    private final DropQueryService drops;
    private final ThrottleService throttle;
    private final ModerationProperties config;
    private final TransactionTemplate write;
    private final Clock clock;

    public PostService(
            PostRepository posts,
            RuleCatalog rules,
            UserService users,
            DropQueryService drops,
            ThrottleService throttle,
            ModerationProperties config,
            TransactionTemplate tx,
            Clock clock) {
        this.posts = posts;
        this.rules = rules;
        this.users = users;
        this.drops = drops;
        this.throttle = throttle;
        this.config = config;
        this.clock = clock;
        this.write = new TransactionTemplate(tx.getTransactionManager());
        this.write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PostRepository.Created create(
            long id, boolean comment, long user, String content, UUID clientId) {
        if (!users.require(user).realNameVerified())
            throw BizException.forbidden("REAL_NAME_REQUIRED", "请先完成实名");
        long drop = comment ? visibleParent(id).dropId() : drops.requireVisible(id).getId();
        String body = content == null ? "" : content.strip();
        if (body.isEmpty()
                || body.codePointCount(0, body.length()) > config.contentMaxChars()
                || body.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n')
                || clientId == null) throw BizException.badRequest("INVALID_REQUEST", "正文或请求编号无效");
        String version = rules.currentVersion();
        var rule = rules.get(version).evaluate(body);
        var now = LocalDateTime.now(clock);
        String reason =
                throttle.state().sensitive()
                        ? "SENSITIVE_WINDOW"
                        : rule.verdict().equals("PASS") ? null : "RULE_" + rule.verdict();
        return write.execute(
                status -> {
                    var existing = posts.existing(user, clientId.toString());
                    if (existing.isPresent())
                        return new PostRepository.Created(existing.get(), false);
                    if (posts.countSince(user, now.minusMinutes(1))
                                    >= config.rateLimit().perMinute()
                            || posts.countSince(user, now.minusDays(1))
                                    >= config.rateLimit().perDay())
                        throw BizException.tooManyRequests("POST_RATE_LIMITED", "发帖太频繁", 60);
                    return posts.insert(
                            new PostRepository.NewPost(
                                    drop,
                                    comment ? id : null,
                                    user,
                                    body,
                                    clientId.toString(),
                                    reason == null ? "POST" : "PRE",
                                    reason,
                                    version,
                                    rule,
                                    now));
                });
    }

    private Post visibleParent(long id) {
        var post =
                posts.get(id)
                        .filter(p -> p.kind().equals("POST") && p.status().visible())
                        .orElseThrow(PostService::missing);
        try {
            drops.requireVisible(post.dropId());
        } catch (BizException hidden) {
            throw missing();
        }
        return post;
    }

    public static BizException missing() {
        return BizException.notFound("POST_NOT_FOUND", "帖子不存在");
    }

    public PageResult<Map<String, Object>> feed(
            long id, boolean comments, boolean mine, int page, int size) {
        if (!mine) {
            if (comments) visibleParent(id);
            else drops.requireVisible(id);
        }
        var filter =
                new PostRepository.Filter(
                        mine || comments ? null : id,
                        comments ? id : null,
                        mine ? id : null,
                        mine ? null : comments ? "COMMENT" : "POST",
                        mine ? null : List.of("VISIBLE", "QUEUED_VISIBLE"),
                        null,
                        null,
                        null,
                        null);
        var found = posts.list(filter, size, PageResult.offsetOf(page, size), comments);
        var authors = users.briefs(found.items().stream().map(Post::authorId).distinct().toList());
        return new PageResult<>(
                found.items().stream()
                        .map(p -> view(p, mine, authors.get(p.authorId()).nickname()))
                        .toList(),
                found.total(),
                page,
                size);
    }

    public Map<String, Object> mine(Post post) {
        return view(post, true, users.require(post.authorId()).getNickname());
    }

    private Map<String, Object> view(Post p, boolean mine, String nickname) {
        var v = new LinkedHashMap<String, Object>();
        v.put("id", p.id());
        v.put("dropId", p.dropId());
        v.put("kind", p.kind());
        v.put("parentId", p.parentId());
        v.put("authorNickname", nickname);
        v.put("content", p.content());
        v.put("createdAt", p.createdAt().atOffset(ZoneOffset.ofHours(8)));
        if (mine) v.put("status", p.status().mine());
        return v;
    }
}
