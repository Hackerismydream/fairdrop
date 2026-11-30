package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DirtiesContext
class DrawCancellationIntegrationTest extends DrawApiTestBase {
    @MockitoSpyBean CommitLog log;

    org.springframework.test.web.servlet.ResultActions cancel(long id, String reason)
            throws Exception {
        return mvc.perform(
                bearer(
                        request(
                                "POST",
                                "/api/admin/drops/" + id + "/cancel",
                                reason == null
                                        ? null
                                        : json.writeValueAsString(Map.of("reason", reason))),
                        adminToken()));
    }

    CommitLog.Head head() {
        return db.sql("SELECT last_seq,last_hash FROM fd_draw_log_head WHERE skin=?")
                .param(SKIN)
                .query(CommitLog.Head.class)
                .single();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lastMillisecondKeepsBothRostersAndVerifiableLog(boolean late) throws Exception {
        long id = create(late).id();
        roster.exclude(id, new DrawRoster.Exclusion(10, DrawRoster.Reason.MANUAL, null, 1));
        roster.freeze(id, false);
        var before = publication.document(id);
        assertThat(before.commitment().lateCommit()).isEqualTo(late);
        String entries = publication.entries(id), exclusions = publication.exclusions(id);
        Instant round = produced(id);
        at(round.minusMillis(1001));
        cancel(id, "门店停业").andExpect(status().isOk());
        String url = "/api/drops/" + id + "/draw";
        var doc = json.readTree(download(url));
        assertThat(doc.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(doc.get("waitingForRandomness").asBoolean()).isFalse();
        var raw = doc.at("/cancellation/record").asText();
        var record = json.readTree(raw);
        assertThat(record.path("reason").asText()).isEqualTo("门店停业");
        assertThat(record.path("cancelledAt").asText())
                .isEqualTo(DrawJson.time(round.minusMillis(1001)));
        assertThat(
                        db.sql("SELECT record_json FROM fd_draw_cancellation WHERE drop_id=?")
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo(raw);
        assertThat(download(url + "/entries.csv")).isEqualTo(entries);
        assertThat(download(url + "/exclusions.csv")).isEqualTo(exclusions);
        mvc.perform(get(url + "/results.csv"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_FILE_UNAVAILABLE"));
        mvc.perform(bearer(get(url + "/me"), userToken()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
        mvc.perform(bearer(get("/api/admin/drops/" + id + "/draw"), adminToken()))
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(bearer(post("/api/admin/drops/" + id + "/draw"), adminToken()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_NOT_OPEN"));
        var lines = log.after(SKIN, 0, id);
        assertThat(lines).extracting(CommitLog.Line::roundNo).containsExactly(1, -1);
        assertThat(download("/api/draws/log?dropId=" + id).lines().count()).isEqualTo(2);
        assertThat(lines.get(1).drawJsonSha256()).isEqualTo(DrawAlgorithm.hash(raw));
        assertThat(head())
                .isEqualTo(new CommitLog.Head(lines.get(1).seq(), lines.get(1).entryHash()));
        assertThat(exportAndVerify(id, doc, List.of("entries.csv", "exclusions.csv")))
                .contains("记录的原因是门店停业");
        at(round.plusSeconds(1));
        advance(id);
        runner.tick();
        assertThat(
                        db.sql("SELECT status FROM fd_draw WHERE drop_id=? AND seed IS NULL")
                                .param(id)
                                .query(String.class)
                                .single())
                .isEqualTo("COMMITTED");
    }

    @Test
    void refusesMissingReasonAndAllStatesAfterCutoff() throws Exception {
        long id = create(false).id();
        roster.freeze(id, false);
        var initial = head();
        cancel(id, "   ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CANCEL_REASON_REQUIRED"));
        Instant time = produced(id);
        at(time.minusSeconds(1));
        cancel(id, "原因")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_CANCEL_CLOSED"));
        at(time);
        cancel(id, "出数时仍在等中继")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DRAW_CANCEL_CLOSED"));
        for (String next : List.of("SEEDED", "DRAWN", "PUBLISHED")) {
            advance(id);
            assertThat(publication.document(id).status()).isEqualTo(next);
            cancel(id, "原因")
                    .andExpect(status().isConflict())
                    .andExpect(
                            jsonPath("$.code")
                                    .value(
                                            next.equals("PUBLISHED")
                                                    ? "DROP_NOT_CANCELLABLE"
                                                    : "DRAW_CANCEL_CLOSED"));
        }
        assertThat(head()).isEqualTo(initial);
        assertThat(log.after(SKIN, 0, id)).hasSize(1);
    }

    @Test
    void waitsForHeadBeforeReadingClock() throws Exception {
        long id = create(false).id();
        roster.freeze(id, false);
        var initial = head();
        Instant deadline = produced(id).minusSeconds(1);
        var attempting = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> request =
                    tx.execute(
                            s -> {
                                log.lock(SKIN);
                                doAnswer(
                                                inv -> {
                                                    attempting.countDown();
                                                    return inv.callRealMethod();
                                                })
                                        .when(log)
                                        .lock(SKIN);
                                var result =
                                        pool.submit(
                                                () ->
                                                        cancel(id, "原因")
                                                                .andExpect(status().isConflict())
                                                                .andExpect(
                                                                        jsonPath("$.code")
                                                                                .value(
                                                                                        "DRAW_CANCEL_CLOSED")));
                                try {
                                    assertThat(attempting.await(8, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException e) {
                                    throw new AssertionError(e);
                                }
                                at(deadline);
                                return result;
                            });
            request.get(10, TimeUnit.SECONDS);
            assertThat(head()).isEqualTo(initial);
            assertThat(publication.document(id).status()).isEqualTo("COMMITTED");
            assertThat(
                            db.sql("SELECT COUNT(*) FROM fd_draw_cancellation WHERE drop_id=?")
                                    .param(id)
                                    .query(Integer.class)
                                    .single())
                    .isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cancellationAppendValidatesTimeAndDigestBeforeChangingHead() throws Exception {
        long id = create(false).id();
        roster.freeze(id, false);
        var line = log.after(SKIN, 0, id).get(0);
        var committed = Instant.parse(line.createdAt());
        var row =
                json.createObjectNode()
                        .put("type", "cancel")
                        .put("cancelVersion", 1)
                        .put("dropId", id)
                        .put("commitmentSha256", line.drawJsonSha256())
                        .put("beaconRound", publication.document(id).commitment().beaconRound())
                        .put("cancelledAt", line.createdAt())
                        .put("reason", "原因");
        var initial = head();
        assertThatThrownBy(() -> log.appendCancellation(SKIN, id, row.toString(), committed))
                .isInstanceOf(IllegalTransactionStateException.class);
        for (ObjectNode bad :
                List.of(
                        row.deepCopy().put("cancelledAt", DrawJson.time(committed.plusMillis(1))),
                        row.deepCopy().put("commitmentSha256", "0".repeat(64)))) {
            assertThatThrownBy(
                            () ->
                                    tx.executeWithoutResult(
                                            s ->
                                                    log.appendCancellation(
                                                            SKIN, id, bad.toString(), committed)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        Instant early = committed.minusMillis(1);
        var tooEarly = row.deepCopy().put("cancelledAt", DrawJson.time(early));
        assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        s ->
                                                log.appendCancellation(
                                                        SKIN, id, tooEarly.toString(), early)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(head()).isEqualTo(initial);
        assertThat(log.after(SKIN, 0, id)).hasSize(1);
        tx.executeWithoutResult(s -> log.appendCancellation(SKIN, id, row.toString(), committed));
        var written = head();
        assertThatThrownBy(
                        () ->
                                tx.executeWithoutResult(
                                        s ->
                                                log.appendCancellation(
                                                        SKIN, id, row.toString(), committed)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(head()).isEqualTo(written);
    }

    @Test
    void preCommitCancellationLeavesNoRecordOrLog() throws Exception {
        long id = create(false).id();
        cancel(id, null).andExpect(status().isOk());
        mvc.perform(get("/api/drops/" + id + "/draw")).andExpect(status().isNotFound());
        assertThat(log.after(SKIN, 0, id)).isEmpty();
        assertThat(
                        db.sql("SELECT COUNT(*) FROM fd_draw_cancellation WHERE drop_id=?")
                                .param(id)
                                .query(Integer.class)
                                .single())
                .isZero();
    }
}
