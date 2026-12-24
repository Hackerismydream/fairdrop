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
        // Maven system properties do not propagate to the Python child. Reject an explicit route
        // override here as well as in the fixture before any temporary schema can be created.
        if (System.getProperties().stringPropertyNames().stream().anyMatch(
                key -> (key.startsWith("spring.") && !key.startsWith("spring.test."))
                        || key.startsWith("fairdrop.registration.management."))) {
            throw new IllegalStateException("External Spring configuration for the isolated customer-service test");
        }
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
