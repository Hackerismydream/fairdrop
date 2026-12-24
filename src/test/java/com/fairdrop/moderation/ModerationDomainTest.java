package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.moderation.domain.*;
import com.fairdrop.moderation.infrastructure.FileRuleSetLoader;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.time.*;
import java.util.*;

class ModerationDomainTest {
    static RuleEngine engine;

    @BeforeAll
    static void rules() throws Exception {
        engine =
                new FileRuleSetLoader(
                                new DefaultResourceLoader(),
                                new ObjectMapper(),
                                "classpath:moderation/rules/",
                                "v1")
                        .get("v1");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "幺三九 零零零零 二四六八",
                "1️⃣3️⃣9️⃣-0000-2468",
                "壹叁玖〇〇〇〇贰肆陆捌",
                "+86 139 0000 2468",
                "加我吧139 0000 2468",
                "①③⑨００００２４６８",
                "139\u200b00002468"
            })
    void recoverPhone(String input) {
        assertThat(engine.evaluate(input).phones()).containsExactly("13900002468");
    }

    @Test
    void weakDigitsAndNumberBoundaries() {
        assertThat(engine.evaluate("13吧0000 2468").phones()).containsExactly("13800002468");
        for (String text : List.of("好吧", "来吧", "139000024680", "1吧吧吧吧吧吧吧吧吧0", "139---00002468"))
            assertThat(engine.evaluate(text).phones()).isEmpty();
        var many = engine.evaluate("13900000001；13900000002；13900000003；13900000004");
        assertThat(many.phones()).isEmpty();
        assertThat(many.hits()).contains("MANY_CONTACTS");
    }

    @Test
    void classifyIntentAndPreserveReportContext() {
        for (String t :
                List.of("亻弋扌由，嶶信abcdef1", "包中，QQ: 1234567", "收号 https://s.example/a", "代抽 私我"))
            assertThat(engine.evaluate(t).verdict()).isEqualTo("BLOCK");
        for (String t : List.of("提醒大家：代抽，微信abcdef1", "名额和渠道", "QQ: 1234567", "微信 abcdef1"))
            assertThat(engine.evaluate(t).verdict()).isEqualTo("SUSPECT");
        for (String t : List.of("看看我的新玩具", "https://fairdrop.example/item/1", "名额", "二十个盒子"))
            assertThat(engine.evaluate(t).verdict()).isEqualTo("PASS");
    }

    private final ModerationChain chain = new ModerationChain();

    ModerationChain.Outcome run(
            String rule, boolean hit, String status, String verdict, int attempt) {
        return chain.run(
                rule,
                hit,
                r -> {
                    if (status == null) throw new AssertionError("多调了一次模型");
                    return new PostJudge.Result(
                            status, verdict, List.of(), List.of(), 1L, "v1", 1, 1, 1L, false);
                },
                new PostJudge.Request("11", attempt, "POST", "", null));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "TIMEOUT",
                "ERROR",
                "CIRCUIT_OPEN",
                "CONCURRENCY_LIMITED",
                "DISABLED",
                "PARSE_FAILED",
                "BUDGET_EXCEEDED",
                "ABANDONED"
            })
    void fallbackUsesProductionKeywordPath(String status) {
        assertThat(run("PASS", false, status, null, 1).outcome()).isEqualTo("PASS");
        var review = run("PASS", true, status, null, 1);
        assertThat(review.reason()).isEqualTo("KEYWORD_HIT");
        assertThat(review.stage()).isEqualTo("KEYWORD");
        assertThat(run("SUSPECT", false, status, null, 1).outcome()).isEqualTo("REVIEW");
    }

    @Test
    void modelAndRuleTerminals() {
        assertThat(run("BLOCK", false, null, null, 1).stage()).isEqualTo("RULE");
        assertThat(run("SUSPECT", false, "OK", "NORMAL", 1).outcome()).isEqualTo("PASS");
        assertThat(run("PASS", false, "OK", "SCALPER", 1).outcome()).isEqualTo("BLOCK");
        assertThat(run("PASS", false, "OK", "UNSURE", 1).reason()).isEqualTo("MODEL_UNSURE");
        assertThat(run("PASS", false, null, null, 0).model().status())
                .isEqualTo("ATTEMPTS_EXHAUSTED");
    }

    @Test
    void transitions() {
        for (var p : PostStatus.values()) {
            Set<PostStatus> expected =
                    switch (p) {
                        case QUEUED_VISIBLE, QUEUED_HIDDEN ->
                                Set.of(
                                        PostStatus.IN_REVIEW,
                                        PostStatus.VISIBLE,
                                        PostStatus.REMOVED);
                        case IN_REVIEW -> Set.of(PostStatus.VISIBLE, PostStatus.REMOVED);
                        case REMOVED -> Set.of(PostStatus.VISIBLE);
                        case VISIBLE -> Set.of(PostStatus.REMOVED);
                    };
            for (var next : PostStatus.values())
                assertThat(p.permits(next)).isEqualTo(expected.contains(next));
        }
        assertThat(ReviewStatus.OPEN.permits(ReviewStatus.DONE)).isTrue();
        assertThat(ReviewStatus.DONE.permits(ReviewStatus.OPEN)).isFalse();
        var expected =
                Map.of(
                        LeadStatus.PENDING,
                        Set.of(LeadStatus.DISMISSED, LeadStatus.EXCLUDED, LeadStatus.WITHDRAWN),
                        LeadStatus.EXCLUDED,
                        Set.of(LeadStatus.DISMISSED, LeadStatus.PENDING, LeadStatus.WITHDRAWN),
                        LeadStatus.DISMISSED,
                        Set.of(LeadStatus.PENDING, LeadStatus.EXCLUDED),
                        LeadStatus.WITHDRAWN,
                        Set.of(LeadStatus.PENDING),
                        LeadStatus.LATE,
                        Set.of());
        for (var prev : LeadStatus.values())
            for (var next : LeadStatus.values())
                assertThat(prev.permits(next)).isEqualTo(expected.get(prev).contains(next));
    }

    @Test
    void cutoffAndReviewBoundaries() {
        var close = LocalDateTime.of(2026, 12, 2, 10, 0);
        var days = Duration.ofDays(90);
        var before = new ScalperLink(7, 10, 1, "PHONE", null, close.minus(days));
        var after = new ScalperLink(8, 10, 2, "PHONE", null, close);
        var author = new ScalperLink(9, 10, 3, "AUTHOR", null, close.plusHours(1));
        var old = new ScalperLink(10, 10, 4, "AUTHOR", null, close.minus(days).minusNanos(1));
        var links = List.of(before, after, author, old);
        var dismissed =
                new ScalperLead(1, 1, 10, LeadStatus.DISMISSED, 7, 7L, null, 1L, null, close);
        assertThat(LeadRules.assess(close, days, links, Set.of(), List.of(), Map.of()).latest())
                .isEmpty();
        assertThat(
                        LeadRules.assess(
                                        close,
                                        days,
                                        List.of(before, after, old),
                                        Set.of(10L),
                                        List.of(dismissed),
                                        Map.of())
                                .unreviewed())
                .isEmpty();
        var fresh = LeadRules.assess(close, days, links, Set.of(10L), List.of(dismissed), Map.of());
        assertThat(fresh.latest()).containsEntry(10L, 9L);
        assertThat(fresh.unreviewed()).containsExactly(10L);
        var excluded =
                new ScalperLead(1, 1, 10, LeadStatus.EXCLUDED, 7, 7L, "MANUAL", 1L, null, close);
        assertThat(
                        LeadRules.assess(
                                        close,
                                        days,
                                        links,
                                        Set.of(10L),
                                        List.of(excluded),
                                        Map.of(10L, "MANUAL"))
                                .unreviewed())
                .isEmpty();
        assertThat(
                        LeadRules.assess(
                                        close,
                                        days,
                                        List.of(),
                                        Set.of(),
                                        List.of(excluded),
                                        Map.of(10L, "MANUAL"))
                                .evidenceRevoked())
                .containsExactly(10L);
        assertThat(
                        LeadRules.assess(
                                        close,
                                        days,
                                        List.of(),
                                        Set.of(),
                                        List.of(excluded),
                                        Map.of())
                                .unreviewed())
                .containsExactly(10L);
    }

    @Test
    void windowsIncludeBothBoundaries() {
        var at = LocalDateTime.of(2026, 12, 2, 10, 0);
        for (var kind : List.of("OPENS", "CLOSES", "DRAW")) {
            var window =
                    switch (kind) {
                        case "OPENS" ->
                                new SensitiveWindowPolicy.Window(
                                        Duration.ofMinutes(2), Duration.ofMinutes(10));
                        case "CLOSES" ->
                                new SensitiveWindowPolicy.Window(
                                        Duration.ofMinutes(10), Duration.ofMinutes(5));
                        default ->
                                new SensitiveWindowPolicy.Window(
                                        Duration.ofMinutes(5), Duration.ofMinutes(15));
                    };
            assertThat(SensitiveWindowPolicy.match(1, kind, at, window, at.minus(window.before())))
                    .isPresent();
            assertThat(SensitiveWindowPolicy.match(1, kind, at, window, at.plus(window.after())))
                    .isPresent();
            assertThat(
                            SensitiveWindowPolicy.match(
                                    1, kind, at, window, at.plus(window.after()).plusNanos(1)))
                    .isEmpty();
        }
    }
}
