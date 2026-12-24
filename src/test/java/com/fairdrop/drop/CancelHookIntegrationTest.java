package com.fairdrop.drop;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.common.BizException;
import com.fairdrop.support.AdminApiTestBase;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@DirtiesContext
@Import(CancelHookIntegrationTest.Config.class)
class CancelHookIntegrationTest extends AdminApiTestBase {
    @TestConfiguration
    static class Config {
        @Bean
        @Order(150)
        Probe probe() {
            return new Probe();
        }
    }

    static class Probe implements CancelHook {
        CancellingDrop seen;
        boolean reject;

        public void onCancelling(CancellingDrop drop) {
            seen = drop;
            if (reject) throw BizException.conflict("TEST_HOOK", "拒绝取消");
        }
    }

    @Autowired AdminDropService drops;
    @Autowired JdbcClient db;
    @Autowired Probe probe;
    @Autowired Clock clock;

    @AfterEach
    void reset() {
        probe.seen = null;
        probe.reject = false;
    }

    long draft() {
        var now = LocalDateTime.now(clock);
        return drops.createDraft(
                        new DropForm(
                                "取消测试",
                                now,
                                now.plusHours(2),
                                now.plusHours(3),
                                30,
                                List.of(new DropForm.SkuForm("甲", 1))))
                .id();
    }

    org.springframework.test.web.servlet.ResultActions cancel(long id, String raw)
            throws Exception {
        return mvc.perform(
                bearer(request("POST", "/api/admin/drops/" + id + "/cancel", raw), adminToken()));
    }

    @Test
    void preCancelStateAndNormalizedReason() throws Exception {
        long id = draft();
        drops.publish(id);
        cancel(id, "{\"reason\":\"  门店停业  \"}").andExpect(status().isOk());
        assertThat(probe.seen)
                .isEqualTo(new CancellingDrop(id, "trendy-toy", DropStatus.PUBLISHED, "门店停业"));
        id = draft();
        cancel(id, null).andExpect(status().isOk());
        assertThat(probe.seen)
                .isEqualTo(new CancellingDrop(id, "trendy-toy", DropStatus.DRAFT, null));
    }

    @Test
    void rejectingHookLeavesDropUnchanged() throws Exception {
        long id = draft();
        probe.reject = true;
        cancel(id, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEST_HOOK"));
        assertThat(drops.detail(id).status()).isEqualTo(DropStatus.DRAFT);
    }

    @Test
    void invalidReasonOrStatusNeverReachesHook() throws Exception {
        long id = draft();
        for (String reason : List.of("a".repeat(201), "a\\nb", "a\\r")) {
            cancel(id, "{\"reason\":\"" + reason + "\"}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (String state : List.of("DRAWN", "CANCELLED")) {
            db.sql("UPDATE fd_drop SET status=? WHERE id=?").params(state, id).update();
            cancel(id, null)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DROP_NOT_CANCELLABLE"));
        }
        cancel(99999999, null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DROP_NOT_FOUND"));
        assertThat(probe.seen).isNull();
    }
}
