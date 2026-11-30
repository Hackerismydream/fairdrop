package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.*;

import java.nio.file.*;

class ModerationDatasetTest {
    @Test
    void checkScripts() throws Exception {
        var p =
                new ProcessBuilder("python3", "-BI", "bench/ai/posts/test_posts.py", "-v")
                        .redirectErrorStream(true)
                        .start();
        String out = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor()).as(out).isZero();
    }

    @Test
    void frozenIntegrity() throws Exception {
        Assumptions.assumeTrue(Files.exists(Path.of("bench/ai/posts/frozen.jsonl")), "frozen 还没生成");
        var p =
                new ProcessBuilder(
                                "python3",
                                "-BI",
                                "bench/ai/posts/test_posts.py",
                                "Dataset.test_frozen")
                        .inheritIO()
                        .start();
        assertThat(p.waitFor()).isZero();
    }
}
