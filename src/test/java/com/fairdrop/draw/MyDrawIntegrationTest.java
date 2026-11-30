package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.auth.LoginUser;
import com.fairdrop.auth.TokenStore;
import com.fairdrop.drop.DropView;
import com.fairdrop.support.SqlRecorder;
import com.fairdrop.user.UserRole;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@DirtiesContext
class MyDrawIntegrationTest extends DrawApiTestBase {
    @Autowired TokenStore tokens;
    @Autowired DrawProperties properties;
    @MockitoSpyBean MyDrawQuery drawQuery;
    private static final long ME = 123450, OTHER = 123451;

    private String token(long user) {
        return tokens.issue(new LoginUser(user, "测试用户", UserRole.USER));
    }

    private JsonNode getAs(String path, long user) {
        try {
            return json.readTree(
                    mvc.perform(bearer(get(path), token(user)))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsByteArray());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private JsonNode me(long id, long user) {
        return getAs("/api/drops/" + id + "/draw/me", user);
    }

    private void enter(DropView drop, long user) {
        db.sql("INSERT INTO fd_registration(drop_id,user_id,sku_id,accepted_at) VALUES (?,?,?,?)")
                .params(drop.id(), user, drop.skus().get(0).id(), drop.opensAt())
                .update();
    }

    private void exclude(long id, long user) {
        roster.exclude(id, new DrawRoster.Exclusion(user, DrawRoster.Reason.MANUAL, "内部备注", 1));
    }

    @Test
    void pendingReadIsPrivateAndNeverBackfillsSnapshot() throws Exception {
        var d = create(false);
        db.sql("UPDATE fd_drop SET config_snapshot=NULL,config_hash=NULL WHERE id=?")
                .param(d.id())
                .update();
        exclude(d.id(), ME);
        String path = "/api/drops/" + d.id() + "/draw/me";
        assertEmptyEntry(me(d.id(), ME), d.id(), "PENDING", "NOT_FROZEN");
        assertThat(
                        db.sql("SELECT config_snapshot IS NULL FROM fd_drop WHERE id=?")
                                .param(d.id())
                                .query(Boolean.class)
                                .single())
                .isTrue();
        mvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        for (String state : List.of("DRAFT", "CANCELLED")) {
            db.sql("UPDATE fd_drop SET status=? WHERE id=?").params(state, d.id()).update();
            mvc.perform(bearer(get(path), token(ME)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
        }
        db.sql("UPDATE fd_drop SET status='PUBLISHED',skin='other' WHERE id=?")
                .param(d.id())
                .update();
        mvc.perform(bearer(get(path), token(ME)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FROZEN", "COMMITTED", "SEEDED", "DRAWN", "PUBLISHED"})
    void eachUserSeesOnlyTheirOwnFrozenOrPublishedEntry(String state) {
        var d = create(false);
        enter(d, ME);
        enter(d, OTHER);
        enter(d, OTHER + 1);
        exclude(d.id(), OTHER + 1);
        roster.freeze(d.id(), false);
        at(produced(d.id()));
        if (state.equals("FROZEN")) {
            // 正常冻结与承诺同事务，构造该过渡状态以验证未公布时的读取规则。
            db.sql("UPDATE fd_draw SET status='FROZEN' WHERE drop_id=?").param(d.id()).update();
        } else {
            int steps = List.of("COMMITTED", "SEEDED", "DRAWN", "PUBLISHED").indexOf(state);
            for (int i = 0; i < steps; i++) advance(d.id());
        }
        var first = me(d.id(), ME);
        var second = me(d.id(), OTHER);
        assertThat(first.path("entryRef").asText())
                .matches("[0-9a-f]{16}")
                .isNotEqualTo(second.path("entryRef").asText());
        for (var answer : List.of(first, second)) {
            assertThat(answer.path("drawStatus").asText()).isEqualTo(state);
            assertThat(answer.path("entry").asText()).isEqualTo("ENTERED");
            assertThat(answer.path("skuId").asLong()).isEqualTo(d.skus().get(0).id());
            assertThat(answer.path("skuName").asText()).isEqualTo("甲");
            assertThat(answer.path("quota").asInt()).isOne();
            if (state.equals("PUBLISHED")) {
                String line =
                        publication
                                .results(d.id())
                                .lines()
                                .filter(s -> s.contains(answer.path("entryRef").asText()))
                                .findFirst()
                                .orElseThrow();
                String[] cols = line.split(",");
                int rank = Integer.parseInt(cols[1]);
                boolean won = Boolean.parseBoolean(cols[4]);
                assertThat(won).isEqualTo(rank <= answer.path("quota").asInt());
                assertThat(answer.at("/drawResult/bucketRank").asInt()).isEqualTo(rank);
                assertThat(answer.at("/drawResult/outcome").asText())
                        .isEqualTo(won ? "WON" : "WAITLIST");
                if (!won)
                    assertThat(answer.at("/drawResult/waitlistPosition").asInt())
                            .isEqualTo(rank - 1);
                else assertThat(answer.at("/drawResult/waitlistPosition").isMissingNode()).isTrue();
            } else {
                assertThat(answer.has("drawResult")).isFalse();
                assertThat(answer.toString()).doesNotContain("bucketRank");
            }
        }
        var excluded = me(d.id(), OTHER + 1);
        assertThat(excluded.path("entry").asText()).isEqualTo("EXCLUDED");
        assertThat(excluded.at("/drawResult/reasonCode").asText()).isEqualTo("MANUAL");
        assertThat(excluded.path("entryRef").asText()).matches("[0-9a-f]{16}");
        assertThat(excluded.toString()).doesNotContain("内部备注", "skuId", "quota", "bucketRank");
        assertEmptyEntry(me(d.id(), OTHER + 2), d.id(), state, "NOT_ENTERED");
    }

    private void assertEmptyEntry(JsonNode result, long id, String state, String entry) {
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.path("dropId").asLong()).isEqualTo(id);
        assertThat(result.path("drawStatus").asText()).isEqualTo(state);
        assertThat(result.path("entry").asText()).isEqualTo(entry);
    }

    @Test
    void mixedPageUsesFourStatementsAndSameSerializedResult() {
        var pending = create(false);
        var entered = create(false);
        var excluded = create(false);
        var won = create(false);
        var wait = create(false);
        var cancelled = create(false);
        // 两个测试账号都登记候补场次，取其中排第二的账号查询整页。
        var snapshot = DropConfigSnapshot.parse(publication.document(wait.id()).configSnapshot());
        String seed =
                DrawAlgorithm.hash(
                        "fixed:" + properties.fixedSeed() + ":" + snapshot.beacon().round());
        var mac = DrawAlgorithm.hmac(DrawAlgorithm.bytes(properties.entryPepper()));
        var pair =
                List.of(880001L, 880002L).stream()
                        .map(
                                user ->
                                        new DrawAlgorithm.Entry(
                                                user,
                                                DrawAlgorithm.entryRef(mac, wait.id(), user),
                                                "sku:" + wait.skus().get(0).id(),
                                                1))
                        .toList();
        var ranks = DrawAlgorithm.rank(wait.id(), seed, pair, k -> 1);
        long user = ranks.get(1).entry().userId();
        enter(wait, ranks.get(0).entry().userId());
        for (var d : List.of(pending, entered, excluded, won, wait, cancelled)) enter(d, user);
        exclude(excluded.id(), user);
        for (var d : List.of(entered, excluded, won, wait, cancelled)) roster.freeze(d.id(), false);
        drops.cancel(cancelled.id(), "门店停业");
        for (var d : List.of(won, wait)) {
            at(produced(d.id()));
            for (int i = 0; i < 3; i++) advance(d.id());
        }
        var recorded = SqlRecorder.record(() -> getAs("/api/users/me/registrations", user));
        assertThat(recorded.sql()).hasSize(5).noneMatch(sql -> sql.toUpperCase().contains("COUNT"));
        assertThat(recorded.sql().get(3)).contains("FROM fd_draw ");
        assertThat(recorded.sql().get(4)).contains("fd_backfill_cursor");
        var page = new HashMap<Long, JsonNode>();
        recorded.result().get("items").forEach(item -> page.put(item.get("dropId").asLong(), item));
        assertThat(page.get(pending.id()).has("entryRef")).isFalse();
        assertThat(page.get(entered.id()).has("drawResult")).isFalse();
        assertThat(page.get(cancelled.id()).has("entryRef")).isTrue();
        assertThat(page.get(cancelled.id()).path("dropStatus").asText()).isEqualTo("CANCELLED");
        assertThat(page.get(excluded.id()).at("/drawResult/outcome").asText())
                .isEqualTo("EXCLUDED");
        assertThat(page.get(won.id()).at("/drawResult/outcome").asText()).isEqualTo("WON");
        assertThat(page.get(wait.id()).at("/drawResult/outcome").asText()).isEqualTo("WAITLIST");
        for (var d : List.of(pending, entered, excluded, won, wait)) {
            var answer = me(d.id(), user);
            assertThat(page.get(d.id()).get("drawResult")).isEqualTo(answer.get("drawResult"));
            assertThat(page.get(d.id()).get("entryRef")).isEqualTo(answer.get("entryRef"));
        }
        db.sql("INSERT INTO fd_order_issue VALUES (?,1,NOW(3)-INTERVAL 11 SECOND,NOW(3))").param(wait.id()).update();
        db.sql("INSERT INTO fd_backfill_cursor(drop_id,bucket_key,quota,last_rank,next_rank) VALUES (?,?,1,2,2)")
                .params(wait.id(),"sku:"+wait.skus().get(0).id()).update();
        var lost=me(wait.id(),user).get("drawResult");
        assertThat(lost.path("outcome").asText()).isEqualTo("LOST");
        assertThat(lost.has("waitlistPosition")).isFalse();
        for (var item:getAs("/api/users/me/registrations",user).get("items")) {
            if (item.get("dropId").asLong()==wait.id()) assertThat(item.get("drawResult")).isEqualTo(lost);
        }
    }

    @Test
    void publicationBetweenListQueriesAppearsOnlyOnTheNextRead() {
        var d = create(false);
        enter(d, ME);
        roster.freeze(d.id(), false);
        at(produced(d.id()));
        advance(d.id());
        advance(d.id());
        assertThat(publication.document(d.id()).status()).isEqualTo("DRAWN");

        // 前三条 SQL 已读完。在独立连接提交公布后让第四条 SQL 继续。
        doAnswer(call -> {
            CompletableFuture.runAsync(() -> advance(d.id())).get(5, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).doCallRealMethod().when(drawQuery).forUser(eq(ME), anyCollection());

        var first = SqlRecorder.record(() -> getAs("/api/users/me/registrations?size=1", ME));
        assertThat(first.sql()).hasSize(4);
        var old = first.result().at("/items/0");
        assertThat(old.path("dropStatus").asText()).isEqualTo("PUBLISHED");
        assertThat(old.has("drawResult")).isFalse();
        var published = getAs("/api/users/me/registrations?size=1", ME).at("/items/0");
        assertThat(published.path("dropStatus").asText()).isEqualTo("DRAWN");
        assertThat(published.at("/drawResult/outcome").asText()).isEqualTo("WON");
    }

    @Test
    void emptySkinStopsAfterOneStatement() {
        tx.executeWithoutResult(
                s -> {
                    db.sql("UPDATE fd_drop SET skin='other' WHERE skin=?").param(SKIN).update();
                    var page = SqlRecorder.record(() -> getAs("/api/users/me/registrations", ME));
                    assertThat(page.result().path("items")).isEmpty();
                    assertThat(page.sql()).hasSize(1);
                    s.setRollbackOnly();
                });
    }
}
