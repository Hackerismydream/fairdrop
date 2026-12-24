package com.fairdrop.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.AdminApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DirtiesContext
@ActiveProfiles(value = {"dev", "bench", "test"}, inheritProfiles = false)
class DrawBenchFixturesIntegrationTest extends AdminApiTestBase {
    private static final String PATH = "/api/admin/bench/draw-fixtures";

    @MockitoSpyBean JdbcClient db;

    @Test
    void rejectsInvalidCountAndNonBenchDatabase() throws Exception {
        String admin = adminToken();
        mvc.perform(bearer(post(PATH).param("users", "1"), admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BENCH_USERS_INVALID"));
        mvc.perform(bearer(post(PATH).param("users", "2"), admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BENCH_DB_REQUIRED"));
    }

    @Test
    void rollsBackDraftSkusAndInsertedRegistrationWhenOneUserIsMissing() throws Exception {
        // 仅替换库名探针的返回值，所有数据和真实事务都在 fairdrop_test。
        assertThat(db.sql("SELECT DATABASE()").query(String.class).single()).isEqualTo("fairdrop_test");
        doReturn(db.sql("SELECT 'fairdrop_bench'")).when(db).sql("SELECT DATABASE()");
        db.sql("INSERT INTO fd_user(phone,nickname,real_name_hash) VALUES (?, '压测用户', REPEAT('a',64))")
                .param(BenchSeeder.phone(1)).update();
        int drops = count("fd_drop");
        int skus = count("fd_drop_sku");
        int registrations = count("fd_registration");
        mvc.perform(bearer(post(PATH).param("users", "2"), adminToken()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BENCH_USERS_NOT_READY"));
        assertThat(count("fd_drop")).isEqualTo(drops);
        assertThat(count("fd_drop_sku")).isEqualTo(skus);
        assertThat(count("fd_registration")).isEqualTo(registrations);
    }

    private int count(String table) {
        return db.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }
}
