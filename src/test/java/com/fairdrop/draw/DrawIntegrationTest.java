package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.drop.AdminDropService;
import com.fairdrop.drop.DropChangeNotifier;
import com.fairdrop.drop.DropForm;
import com.fairdrop.drop.DropView;
import com.fairdrop.drop.DropStateService;
import com.fairdrop.registration.RegistrationScanService;
import com.fairdrop.support.AdminApiTestBase;
import com.fairdrop.support.Await;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.IllegalTransactionStateException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@org.springframework.test.annotation.DirtiesContext
@RecordApplicationEvents
class DrawIntegrationTest extends AdminApiTestBase {
    @Autowired DrawRoster roster;
    @Autowired DrawRunner runner;
    @Autowired CommitLog commitLog;
    @Autowired DrawPublication publication;
    @Autowired JdbcClient db;
    @Autowired AdminDropService drops;
    @Autowired DropStateService dropState;
    @Autowired DrawConfiguration configurations;
    @Autowired RegistrationScanService registrations;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;
    @Autowired ApplicationEvents events;
    @TempDir Path directory;
    @org.springframework.boot.test.web.server.LocalServerPort int port;

    private DropView published(LocalDateTime close, LocalDateTime draw) {
        var form =
                new DropForm(
                        "抽签",
                        close.minusHours(2),
                        close,
                        draw,
                        30,
                        List.of(new DropForm.SkuForm("款式一", 1), new DropForm.SkuForm("款式二", 1)));
        return drops.publish(drops.createDraft(form).id());
    }

    private void insertRegistration(DropView drop, long user) {
        db.sql("INSERT INTO fd_registration(drop_id,user_id,sku_id,accepted_at) VALUES (?,?,?,?)")
                .params(drop.id(), user, drop.skus().get(0).id(), drop.opensAt())
                .update();
    }

    @Test
    void concurrentFreezeLeasesRollbackAndOfflineReplay() throws Exception {
        // 迁移之前已发布的场次没有快照，首次访问按库中时间固定。静置期已经过去。
        var now = LocalDateTime.now(clock);
        var form =
                new DropForm(
                        "旧场次",
                        now.minusHours(2),
                        now.minusHours(1),
                        now.plusSeconds(20),
                        30,
                        List.of(new DropForm.SkuForm("款式一", 1)));
        var drop = drops.createDraft(form);
        long id = drop.id();
        db.sql("UPDATE fd_drop SET status='PUBLISHED' WHERE id=?").param(id).update();
        String url = "/api/drops/" + id + "/draw";
        String adminUrl = "/api/admin/drops/" + id + "/draw";
        String admin = adminToken();
        mvc.perform(post(adminUrl)).andExpect(status().isUnauthorized());
        mvc.perform(bearer(post(adminUrl), userToken())).andExpect(status().isForbidden());
        String before = download(url);
        assertThat(before)
                .contains("PENDING", "configHash", "configSnapshot")
                .doesNotContain("commitment");
        mvc.perform(get(url + "/entries.csv")).andExpect(status().isConflict());
        for (long user : List.of(714001L, 714002L, 714003L)) insertRegistration(drop, user);
        mvc.perform(
                        bearer(
                                request(
                                        "POST",
                                        adminUrl + "/exclusions",
                                        "{\"userId\":714003,\"reasonCode\":\"MANUAL\"}"),
                                admin))
                .andExpect(status().isNoContent());
        mvc.perform(bearer(request("POST", adminUrl+"/exclusions", "{\"userId\":714009,\"reasonCode\":1}"), admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"));
        var exclusions = roster.exclusions(id);
        assertThat(exclusions).hasSize(1);

        // 在冻结事务最后一笔写入制造故障，检查名单、链头和承诺能一起回滚。
        String logTable = "fd_draw_commit_log";
        failureConstraint(logTable, "drop_id<>" + id, () -> roster.freeze(id, false));
        assertThat(count("fd_draw_entry", id)).isZero();
        assertThat(count("fd_draw", id)).isZero();
        together(
                10,
                () -> {
                    roster.freeze(id, false);
                    return true;
                });
        assertThat(count("fd_draw", id)).isOne();
        assertThat(count(logTable, id)).isOne();
        var document = publication.document(id);
        assertThat(document.waitingForRandomness()).isTrue();
        assertThat(document.commitment().lateCommit()).isFalse();
        assertThat(document.commitment().entryCount()).isEqualTo(2);
        insertRegistration(drop, 714004);
        mvc.perform(bearer(delete(adminUrl + "/exclusions").param("userId", "714003"), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_FROZEN"));
        mvc.perform(get(url + "/results.csv")).andExpect(status().isConflict());
        assertThat(publication.entries(id)).doesNotContain("714001", "714002", "714003", "714004");
        var committed = work(id);
        var claims =
                together(2, () -> runner.claim(committed, java.util.UUID.randomUUID().toString()));
        assertThat(claims).containsExactlyInAnyOrder(true, false);
        db.sql("UPDATE fd_draw SET lease_until=NOW(3)-INTERVAL 1 SECOND WHERE id=?")
                .param(committed.id())
                .update();
        runner.advance(committed);
        assertThat(publication.document(id).status()).isEqualTo("COMMITTED");
        var snapshot = DropConfigSnapshot.parse(document.configSnapshot());
        var available = snapshot.beacon().chain().time(document.commitment().beaconRound());
        Await.until(Duration.ofSeconds(25), "已到轮次", clock::instant, t -> !t.isBefore(available));

        for (String next : List.of("SEEDED", "DRAWN", "PUBLISHED")) {
            var w = work(id);
            failureConstraint(
                    "fd_draw",
                    "drop_id<>" + id + " OR status<>'" + next + "'",
                    () -> runner.advance(w));
            assertThat(work(id).status()).isEqualTo(w.status());
            if (next.equals("DRAWN")) assertThat(count("fd_draw_result", id)).isZero();
            runner.advance(w);
            assertThat(work(id).status()).isEqualTo(next);
        }
        assertThat(
                        events.stream(DropChangeNotifier.Drawn.class)
                                .filter(e -> e.dropId() == id)
                                .count())
                .isOne();
        // 模拟已公布、进程还没记录通知回执时退出；下一次扫描可补送，只重复缓存失效事件。
        db.sql("UPDATE fd_draw SET notified_at=NULL WHERE drop_id=?").param(id).update();
        runner.tick();
        runner.tick();
        assertThat(
                        events.stream(DropChangeNotifier.Drawn.class)
                                .filter(e -> e.dropId() == id)
                                .count())
                .isEqualTo(2);
        String dropStatus =
                db.sql("SELECT status FROM fd_drop WHERE id=?")
                        .param(id)
                        .query(String.class)
                        .single();
        assertThat(dropStatus).isEqualTo("DRAWN");
        String publicDrop = "$.drops[?(@.id == " + id + ")]";
        mvc.perform(get("/api/drops"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(publicDrop + ".status", org.hamcrest.Matchers.contains("DRAWN")))
                .andExpect(jsonPath(publicDrop + ".phase", org.hamcrest.Matchers.contains("CLOSED")));
        assertThat(count("fd_draw_result", id)).isEqualTo(2);
        Files.writeString(directory.resolve("draw.json"), download(url));
        for (String file : List.of("entries.csv", "exclusions.csv", "results.csv"))
            Files.writeString(directory.resolve(file), download(url + "/" + file));
        Files.writeString(directory.resolve("log.ndjson"), download("/api/draws/log"));
        assertThat(verify(true)).contains("2 行一致");
        var online =
                new ProcessBuilder(
                                "python3",
                                "-I",
                                "tools/draw-verify/verify_draw.py",
                                "--base-url",
                                "http://127.0.0.1:" + port,
                                "--drop",
                                Long.toString(id),
                                "--log")
                        .redirectErrorStream(true)
                        .start();
        String output = new String(online.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(online.waitFor()).as(output).isZero();
        for (String name : List.of("results.csv", "entries.csv", "draw.json", "log.ndjson")) {
            Path file = directory.resolve(name);
            String original = Files.readString(file);
            String changed;
            if (name.equals("draw.json")) {
                var tree = (ObjectNode) json.readTree(original);
                tree.put("seed", "0".repeat(64));
                changed = tree.toString();
            } else if (name.equals("log.ndjson")) {
                changed = original.replaceFirst("\"entryHash\":\".", "\"entryHash\":\"X");
            } else {
                changed = "X" + original.substring(1);
            }
            Files.writeString(file, changed);
            assertThat(verify(false)).contains("复算失败");
            Files.writeString(file, original);
        }
    }

    @Test
    void simultaneousDrawsExtendOneLogChainAndEmptyRostersHaveAnEmptyFile() throws Exception {
        LocalDateTime now = LocalDateTime.now(clock);
        var form = new DropForm("并发承诺", now.minusHours(2), now.minusHours(1), now.plusMinutes(1), 30,
                List.of(new DropForm.SkuForm("款", 1)));
        long first = drops.createDraft(form).id();
        long second = drops.createDraft(form).id();
        db.sql("UPDATE fd_drop SET status='PUBLISHED' WHERE id IN (?,?)").params(first, second).update();
        long after = db.sql("SELECT COALESCE(MAX(seq),0) FROM fd_draw_commit_log WHERE skin='trendy-toy'")
                .query(Long.class).single();
        var ids = new java.util.concurrent.ConcurrentLinkedQueue<>(List.of(first, second));
        together(2, () -> {
            roster.freeze(ids.remove(), false);
            return true;
        });
        var lines = commitLog.after("trendy-toy", after);
        assertThat(lines).extracting(CommitLog.Line::dropId).containsExactlyInAnyOrder(first, second);
        assertThat(lines.get(1).prevHash()).isEqualTo(lines.get(0).entryHash());
        assertThat(lines.get(1).seq()).isEqualTo(lines.get(0).seq() + 1);
        assertThat(commitLog.after("trendy-toy", lines.get(0).seq())).containsExactly(lines.get(1));
        assertThat(publication.entries(first)).isEmpty();
        assertThat(publication.document(first).commitment().listHash()).isEqualTo(DrawAlgorithm.hash(""));
    }

    @Test
    void freezeBeforeCloseReportsReadinessReasonsAndKeepsPublishedSnapshot() throws Exception {
        var close = LocalDateTime.now(clock).plusHours(1);
        var drop = published(close, close.plusMinutes(10));
        String path = "/api/admin/drops/" + drop.id() + "/draw";
        mvc.perform(bearer(post(path), adminToken()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_NOT_READY"))
                .andExpect(jsonPath("$.reasons[0]").isString());
        assertThat(count("fd_draw", drop.id())).isZero();
        String hash =
                db.sql("SELECT config_hash FROM fd_drop WHERE id=?")
                        .param(drop.id())
                        .query(String.class)
                        .single();
        var original = publication.document(drop.id());
        assertThat(original.configHash()).isEqualTo(hash);
        assertThat(roster.closeForBench(drop.id(), close.minusMinutes(1))).isTrue();
        var shortened = publication.document(drop.id());
        assertThat(shortened.configHash()).isNotEqualTo(hash);
        assertThat(shortened.freezeAt()).isEqualTo(original.freezeAt());
        assertThat(DropConfigSnapshot.parse(shortened.configSnapshot()).beacon())
                .isEqualTo(DropConfigSnapshot.parse(original.configSnapshot()).beacon());
        drops.cancel(drop.id());
        mvc.perform(get("/api/drops/" + drop.id() + "/draw")).andExpect(status().isNotFound());
    }

    @Test
    void stateChangesLocksAndStreamingRequireCallerTransaction() {
        var now = LocalDateTime.now(clock);
        assertThatThrownBy(() -> dropState.lockForUpdate(1)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> dropState.markDrawn(1)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> dropState.shortenCloseForBench(1, now)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> registrations.scan(1, row -> {})).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void publishedHashMatchesTheEditedDraftPreviewAndCannotBePinnedAgain() {
        var now = LocalDateTime.now(clock);
        var form = new DropForm("预览", now, now.plusHours(1), now.plusHours(2), 30,
                List.of(new DropForm.SkuForm("甲", 1)));
        long id = drops.createDraft(form).id();
        var first = DrawAlgorithm.hash(configurations.preview(id).canonicalJson());
        drops.updateDraft(id, new DropForm(form.title(), form.opensAt(), form.closesAt(), form.drawAt(),
                form.paymentWindowMinutes(), List.of(new DropForm.SkuForm("乙", 3))));
        var edited = DrawAlgorithm.hash(configurations.preview(id).canonicalJson());
        assertThat(edited).isNotEqualTo(first);
        drops.publish(id);
        assertThat(configHash(id)).isEqualTo(edited);
        assertThatThrownBy(() -> configurations.pinPublished(id)).isInstanceOf(IllegalStateException.class)
                .hasMessage("发售已经固定过快照");
        assertThat(configHash(id)).isEqualTo(edited);
    }

    // 模拟尚未固定快照的历史发售，登记和静置均已结束。
    private long closedDrop() {
        var now = LocalDateTime.now(clock);
        long id = drops.createDraft(new DropForm("到期发售", now.minusHours(3), now.minusHours(2),
                now.minusHours(1), 30, List.of(new DropForm.SkuForm("款式", 2)))).id();
        db.sql("UPDATE fd_drop SET status='PUBLISHED' WHERE id=?").param(id).update();
        return id;
    }

    @Test
    void dueCandidatesRequireActivePublishedClosedUnfrozenDropWithinMargin() {
        long id = closedDrop();
        assertThat(runner.dueIds()).contains(id);
        db.sql("UPDATE fd_drop SET skin='another-skin' WHERE id=?").param(id).update();
        assertThat(runner.dueIds()).doesNotContain(id);
        db.sql("UPDATE fd_drop SET skin='trendy-toy',status='CANCELLED' WHERE id=?").param(id).update();
        assertThat(runner.dueIds()).doesNotContain(id);
        db.sql("UPDATE fd_drop SET status='PUBLISHED',draw_freeze_at=? WHERE id=?")
                .params(LocalDateTime.now(clock).plusHours(1), id).update();
        assertThat(runner.dueIds()).doesNotContain(id);

        db.sql("UPDATE fd_drop SET draw_freeze_at=NULL WHERE id=?").param(id).update();
        roster.freeze(id, false);
        assertThat(runner.dueIds()).doesNotContain(id);

        var future = LocalDateTime.now(clock).plusHours(1);
        long open = published(future, future).id();
        db.sql("UPDATE fd_drop SET draw_freeze_at=NULL WHERE id=?").param(open).update();
        assertThat(runner.dueIds()).doesNotContain(open);
    }

    @Test
    void pendingCandidatesRespectDropStatusSkinLeaseAndNotificationReceipt() {
        long id = closedDrop();
        roster.freeze(id, false);
        var committed = work(id);
        assertThat(runner.pending()).contains(committed);
        db.sql("UPDATE fd_draw SET lease_until=NOW(3)+INTERVAL 1 HOUR WHERE drop_id=?").param(id).update();
        assertThat(runner.pending()).doesNotContain(committed);
        db.sql("UPDATE fd_draw SET lease_until=NULL WHERE drop_id=?").param(id).update();
        db.sql("UPDATE fd_drop SET status='CANCELLED' WHERE id=?").param(id).update();
        assertThat(runner.pending()).doesNotContain(committed);
        db.sql("UPDATE fd_drop SET status='PUBLISHED',skin='another-skin' WHERE id=?").param(id).update();
        assertThat(runner.pending()).doesNotContain(committed);

        db.sql("UPDATE fd_drop SET status='DRAWN',skin='trendy-toy' WHERE id=?").param(id).update();
        db.sql("UPDATE fd_draw SET status='PUBLISHED',seed=REPEAT('0',64) WHERE drop_id=?").param(id).update();
        var published = work(id);
        assertThat(runner.pending()).contains(published);
        db.sql("UPDATE fd_draw SET notified_at=NOW(3) WHERE drop_id=?").param(id).update();
        assertThat(runner.pending()).doesNotContain(published);
    }

    @Test
    void benchClosePreservesFrozenDeadlineAndHash() {
        long id = closedDrop();
        var close = drops.detail(id).closesAt();
        roster.freeze(id, false);
        String hash = configHash(id);
        assertThat(roster.closeForBench(id, close.minusMinutes(1))).isFalse();
        assertThat(drops.detail(id).closesAt()).isEqualTo(close);
        assertThat(configHash(id)).isEqualTo(hash);
    }

    @Test
    void benchCloseRollsBackDeadlineIfClearingHashFails() {
        var now = LocalDateTime.now(clock);
        long id = drops.createDraft(new DropForm("提前截止回滚", now, now.plusHours(1),
                now.plusHours(2), 30, List.of(new DropForm.SkuForm("甲", 1)))).id();
        var close = drops.publish(id).closesAt();
        String hash = configHash(id);
        failureConstraint("fd_drop", "title <> '提前截止回滚' OR config_hash IS NOT NULL",
                () -> roster.closeForBench(id, close.minusMinutes(1)));
        assertThat(drops.detail(id).closesAt()).isEqualTo(close);
        assertThat(configHash(id)).isEqualTo(hash);
    }

    @Test
    void benchCloseRejectsLaterDeadlineAndCancelledDrop() {
        var future = LocalDateTime.now(clock).plusHours(1);
        var drop = published(future, future.plusHours(1));
        var close = drop.closesAt();
        long id = drop.id();
        String hash = configHash(id);
        assertThat(roster.closeForBench(id, close)).isFalse();
        assertThat(roster.closeForBench(id, close.plusMinutes(1))).isFalse();
        assertThat(configHash(id)).isEqualTo(hash);
        drops.cancel(id);
        assertThat(roster.closeForBench(id, close.minusMinutes(1))).isFalse();
        assertThat(configHash(id)).isEqualTo(hash);
        assertThat(drops.detail(id).closesAt()).isEqualTo(close);
    }

    private String configHash(long id) {
        return db.sql("SELECT config_hash FROM fd_drop WHERE id=?").param(id).query(String.class).single();
    }

    private String download(String path) throws Exception {
        return mvc.perform(get(path))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private String verify(boolean success) throws Exception {
        var process =
                new ProcessBuilder(
                                "python3",
                                "-I",
                                "tools/draw-verify/verify_draw.py",
                                directory.toString(),
                                "--log")
                        .redirectErrorStream(true)
                        .start();
        String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(result).isEqualTo(success ? 0 : 1);
        return result;
    }

    private DrawRunner.Work work(long id) {
        return db.sql("SELECT id,drop_id,round_no,status FROM fd_draw WHERE drop_id=?")
                .param(id)
                .query(DrawRunner.Work.class)
                .single();
    }

    private int count(String table, long dropId) {
        return db.sql("SELECT COUNT(*) FROM " + table + " WHERE drop_id=?")
                .param(dropId)
                .query(Integer.class)
                .single();
    }

    private void failureConstraint(String table, String condition, Runnable action) {
        db.sql(
                        "ALTER TABLE "
                                + table
                                + " ADD CONSTRAINT draw_test_failure CHECK ("
                                + condition
                                + ")")
                .update();
        try {
            assertThatThrownBy(action::run).isInstanceOf(DataAccessException.class);
        } finally {
            db.sql("ALTER TABLE " + table + " DROP CHECK draw_test_failure").update();
        }
    }

    private static List<Boolean> together(int n, Callable<Boolean> call) throws Exception {
        var pool = Executors.newFixedThreadPool(n);
        var ready = new CountDownLatch(n);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < n; i++)
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    return call.call();
                                }));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var result = new ArrayList<Boolean>();
            for (var f : futures) result.add(f.get(15, TimeUnit.SECONDS));
            return result;
        } finally {
            pool.shutdownNow();
        }
    }
}
