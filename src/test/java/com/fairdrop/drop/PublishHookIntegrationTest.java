package com.fairdrop.drop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.common.BizException;
import com.fairdrop.support.AdminApiTestBase;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;

@Import(PublishHookIntegrationTest.HookConfig.class)
@DirtiesContext
class PublishHookIntegrationTest extends AdminApiTestBase {
    @TestConfiguration
    static class HookConfig {
        @Bean
        @Order(150)
        ProbeHook probeHook(JdbcClient db) {
            return new ProbeHook(db);
        }
    }

    static class ProbeHook implements PublishHook {
        private final JdbcClient db;
        boolean reject;
        String observedHash;

        ProbeHook(JdbcClient db) {
            this.db = db;
        }

        @Override
        public void onPublishing(PublishingDrop drop) {
            observedHash = db.sql("SELECT config_hash FROM fd_drop WHERE id=?")
                    .param(drop.id()).query(String.class).single();
            if (reject) throw BizException.conflict("TEST_HOOK", "拒绝发布");
        }
    }

    @Autowired ProbeHook probe;
    @Autowired AdminDropService drops;
    @Autowired JdbcClient db;
    @Autowired Clock clock;

    @AfterEach
    void resetHook() {
        probe.reject = false;
        probe.observedHash = null;
    }

    private long draft() {
        var now = LocalDateTime.now(clock);
        return drops.createDraft(new DropForm("发布钩子", now, now.plusHours(1), now.plusHours(2),
                30, List.of(new DropForm.SkuForm("甲", 1)))).id();
    }

    @Test
    void laterHookReadsHashFromPublishingTransaction() {
        long id = draft();
        drops.publish(id);
        assertThat(probe.observedHash).matches("[0-9a-f]{64}").isEqualTo(db.sql(
                "SELECT config_hash FROM fd_drop WHERE id=?").param(id).query(String.class).single());
    }

    @Test
    void rejectionRollsBackStatusAndPinnedSnapshot() throws Exception {
        probe.reject = true;
        long id = draft();
        mvc.perform(bearer(post("/api/admin/drops/" + id + "/publish"), adminToken()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEST_HOOK"));
        assertThat(probe.observedHash).matches("[0-9a-f]{64}");
        assertThat(db.sql("""
                SELECT COUNT(*) FROM fd_drop WHERE id=? AND status='DRAFT'
                AND config_snapshot IS NULL AND config_hash IS NULL AND draw_freeze_at IS NULL
                """).param(id).query(Integer.class).single()).isOne();
    }
}
