package com.fairdrop.cs.interfaces;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.cs.application.*;
import com.fairdrop.cs.domain.*;
import com.fairdrop.support.IntegrationTestBase;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class CsMaintenanceIntegrationTest extends IntegrationTestBase {
    @Autowired JdbcTemplate db;
    @Autowired CsProperties config;
    @Autowired CsRepository repo;
    @Autowired CsTurnService turns;
    @Autowired CsActionService actions;

    CsSession seed(String no, int age) {
        repo.create(77001, no, null);
        var s = repo.session(no).orElseThrow();
        repo.attached(s.id(), no);
        repo.message(s.id(), 1, "USER", "test-" + no, "保留期样本", null, null, null);
        db.update(
                "INSERT INTO fd_cs_action(action_no,session_id,user_id,turn_no,order_no,expires_at)"
                        + " VALUES(?,?,?,1,'FDsample',NOW(3))",
                "CA" + no,
                s.id(),
                s.userId());
        db.update(
                "INSERT INTO fd_cs_dsh_session(session_id,header,fence) VALUES(?,JSON_OBJECT(),1)",
                no);
        db.update(
                "INSERT INTO fd_cs_dsh_event(session_id,seq,event) VALUES(?,0,JSON_OBJECT())", no);
        db.update(
                "INSERT INTO fd_cs_turn_stat(dsh_session_id,kind,plugin_turn,steps,started_at)"
                        + " VALUES(?,'TURN',1,1,NOW(6))",
                no);
        db.update(
                "UPDATE fd_cs_session SET"
                        + " last_active_at=TIMESTAMPADD(DAY,-?,NOW(3)),status='HANDOFF' WHERE id=?",
                age,
                s.id());
        return repo.session(no).orElseThrow();
    }

    @Test
    void purgeUsesLastActivityAndRemovesRecordsAcrossAllSixTables() {
        var old = seed("cs-old", 31);
        var recent = seed("cs-recent", 29);
        var jobs = new CsJobs(repo, config, mock(AgentGateway.class), turns, actions);
        try {
            jobs.purgeOld();
        } finally {
            jobs.stop();
        }
        assertThat(repo.session(old.sessionNo())).isEmpty();
        assertThat(repo.messages(old.id())).isEmpty();
        assertThat(repo.actions(old.id())).isEmpty();
        assertThat(repo.session(recent.sessionNo())).isPresent();
        assertThat(repo.messages(recent.id())).hasSize(1);
        assertThat(repo.actions(recent.id())).hasSize(1);
        for (String table : List.of("fd_cs_dsh_event", "fd_cs_dsh_session", "fd_cs_turn_stat")) {
            String column = table.endsWith("stat") ? "dsh_session_id" : "session_id";
            String sql = "SELECT COUNT(*) FROM " + table + " WHERE " + column + "=?";
            assertThat(db.queryForObject(sql, Integer.class, old.sessionNo())).isZero();
            assertThat(db.queryForObject(sql, Integer.class, recent.sessionNo())).isOne();
        }
        assertThat(repo.closeIdle(recent.id(), Duration.ofHours(24))).isFalse();
    }

    @Test
    void sameMaintenanceTaskDoesNotOverlapAndUsesItsOwnExecutor() throws Exception {
        var pool = mock(AgentGateway.class);
        when(pool.ownsDirectory()).thenReturn(true);
        var jobs = new CsJobs(repo, config, pool, turns, actions);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var count = new AtomicInteger();
        var thread = new AtomicReference<String>();
        Runnable first =
                () -> {
                    thread.set(Thread.currentThread().getName());
                    count.incrementAndGet();
                    started.countDown();
                    try {
                        release.await(4, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                };
        try {
            jobs.submit("purge", first);
            assertThat(started.await(4, TimeUnit.SECONDS)).isTrue();
            jobs.submit("purge", count::incrementAndGet);
            jobs.submit("idle", done::countDown);
            assertThat(done.await(4, TimeUnit.SECONDS)).isTrue();
            assertThat(count).hasValue(1);
            assertThat(thread.get()).startsWith("cs-maintenance");
        } finally {
            release.countDown();
            jobs.stop();
        }
    }

    @Test
    void restartRevokesTokensAndRecoversOnlyUnclaimedInterruptedTurns() {
        var old = seed("cs-recover", 1);
        db.update(
                "UPDATE fd_cs_session SET"
                    + " status='ACTIVE',turn_state='RUNNING',turn_started_at=NOW(3),turns=2 WHERE"
                    + " id=?",
                old.id());
        String hash = CsIds.hash("synthetic-previous-credential");
        repo.token(old.id(), hash);
        assertThat(repo.byToken(hash)).isPresent();
        turns.recover(false);
        assertThat(repo.messages(old.id())).hasSize(1);
        turns.recover(true);
        turns.recover(true);
        assertThat(repo.byToken(hash)).isEmpty();
        assertThat(repo.messages(old.id())).hasSize(2);
        assertThat(repo.messages(old.id()).get(1).errorCode()).isEqualTo("APP_RESTARTED");
        assertThat(repo.session(old.sessionNo()).orElseThrow().turnState()).isEqualTo("IDLE");
        db.update(
                "UPDATE fd_cs_session SET"
                    + " turn_state='RUNNING',turn_started_at=TIMESTAMPADD(DAY,-1,NOW(3)),turns=3"
                    + " WHERE id=?",
                old.id());
        turns.recover(false);
        assertThat(repo.messages(old.id()).get(2).errorCode()).isEqualTo("APP_ERROR");
    }

    @Test
    void idleSweepClosesOnlyInactiveAutomaticConversations() {
        var active = seed("cs-idle", 2);
        var handoff = seed("cs-handoff", 2);
        db.update("UPDATE fd_cs_session SET status='ACTIVE' WHERE id=?", active.id());
        var pool = mock(AgentGateway.class);
        when(pool.ownsDirectory()).thenReturn(true);
        var jobs = new CsJobs(repo, config, pool, turns, actions);
        try {
            jobs.idle();
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(4))
                    .until(
                            () ->
                                    repo.session(active.sessionNo())
                                            .orElseThrow()
                                            .status()
                                            .equals("CLOSED"));
            assertThat(repo.session(active.sessionNo()).orElseThrow().closeReason())
                    .isEqualTo("IDLE");
            assertThat(repo.session(handoff.sessionNo()).orElseThrow().status())
                    .isEqualTo("HANDOFF");
        } finally {
            jobs.stop();
        }
    }

    @Test
    void disabledModuleKeepsStatusPublicAndRejectsBusinessRequests() throws Exception {
        mvc.perform(get("/api/cs/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        String token = login("13762810091");
        mvc.perform(bearer(post("/api/cs/sessions"), token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CS_DISABLED"));
    }
}
