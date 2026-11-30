package com.fairdrop.cs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

@Tag("cs-e2e")
class CsE2eTest {
    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    void realAgentUsesBoundToolsAndResumesItsConversation() throws Exception {
        var builder =
                new ProcessBuilder("python3", "-B", "bench/ai/cs/e2e.py").redirectErrorStream(true);
        builder.environment()
                .put(
                        "FAIRDROP_CS_FIXTURE_CLASSPATH",
                        System.getProperty(
                                "surefire.test.class.path", System.getProperty("java.class.path")));
        Process process = builder.start();
        try (var output = process.getInputStream()) {
            output.transferTo(System.out);
            assertEquals(0, process.waitFor());
        } finally {
            process.destroy();
        }
    }
}
