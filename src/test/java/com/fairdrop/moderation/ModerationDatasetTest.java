package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.*;

class ModerationDatasetTest {
    @Test
    void checkScripts() throws Exception {
        var p =
                new ProcessBuilder("python3", "-BI", "-m", "unittest", "discover",
                                "-s", "bench/ai/posts", "-v")
                        .redirectErrorStream(true)
                        .start();
        String out = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor()).as(out).isZero();
    }

    @Test
    void frozenIntegrity() throws Exception {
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
