package com.fairdrop.moderation;

import com.fairdrop.support.AdminApiTestBase;

import org.junit.jupiter.api.AfterAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;

abstract class ModerationTestBase extends AdminApiTestBase {
    @AfterAll
    static void clearModerationData(@Autowired JdbcClient db) {
        // Readiness deliberately looks across drops. A queued test post would block unrelated
        // registration tests if their cached Spring context reuses the test database.
        for (String table :
                List.of("fd_scalper_lead", "fd_scalper_link", "fd_post_review", "fd_post")) {
            db.sql("DELETE FROM " + table).update();
        }
    }
}
