package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.draw.DrawRunner;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.moderation.domain.PostRepository;

import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.List;
import java.util.concurrent.*;

@DirtiesContext
@TestPropertySource(
        properties = {
            "fairdrop.draw.scheduled=true",
            "fairdrop.moderation.relay.interval=100ms",
            "fairdrop.moderation.lead.sync-interval=100ms"
        })
class ModerationScheduleIntegrationTest extends ModerationTestBase {
    @MockitoSpyBean PostRepository posts;
    @MockitoSpyBean DropQueryService drops;
    @MockitoSpyBean DrawRunner draw;

    @Test
    void workUsesPrivateExecutorsWithoutTakingOverDrawScheduler() throws Exception {
        var relay = new CompletableFuture<String>();
        var sync = new CompletableFuture<String>();
        var freeze = new CompletableFuture<String>();
        doAnswer(
                        call -> {
                            relay.complete(Thread.currentThread().getName());
                            return List.of();
                        })
                .when(posts)
                .due(any(), anyInt());
        doAnswer(
                        call -> {
                            sync.complete(Thread.currentThread().getName());
                            return List.of();
                        })
                .when(drops)
                .publishedIds();
        doAnswer(
                        call -> {
                            freeze.complete(Thread.currentThread().getName());
                            return null;
                        })
                .when(draw)
                .tick();
        assertThat(relay.get(6, TimeUnit.SECONDS)).startsWith("moderation-relay");
        assertThat(sync.get(6, TimeUnit.SECONDS)).startsWith("moderation-lead-sync-");
        assertThat(freeze.get(6, TimeUnit.SECONDS)).startsWith("scheduling-");
    }
}
