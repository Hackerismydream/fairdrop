package com.fairdrop.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestCommandTest {
    @TempDir Path directory;

    // 同一 PID 先写就绪标记，再持有输出描述符等待；杀掉它后无需等待其自然退出。
    private List<String> waitingProcess(Path pid) {
        return List.of("sh", "-c", "echo $$ > \"$1\"; echo \"$2\"; exec sleep 20", "probe",
                pid.toString(), "private-argument");
    }

    private void assertReaped(Path pid) throws Exception {
        long id = Long.parseLong(Files.readString(pid).trim());
        assertThat(ProcessHandle.of(id).filter(ProcessHandle::isAlive)).isEmpty();
    }

    @Test
    void timeoutKillsAndReapsBeforeReturning() throws Exception {
        Path pid = directory.resolve("timeout.pid");
        long start = System.nanoTime();
        assertThatThrownBy(() -> TestCommand.run("probe replica", waitingProcess(pid), Duration.ofSeconds(1)))
                .hasMessage("probe replica 超时");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertReaped(pid);
    }

    @Test
    void nonzeroExitReportsOnlyTheOperationAndNode() {
        List<String> command = List.of("sh", "-c", "echo \"$1\" >&2; exit 3", "probe", "private-argument");
        assertThatThrownBy(() -> TestCommand.run("probe replica", command, Duration.ofSeconds(5)))
                .hasMessage("probe replica 退出码 3");
    }

    @Test
    void interruptionKillsAndReapsAndRestoresInterruptFlag() throws Exception {
        Path pid = directory.resolve("interrupt.pid");
        AtomicReference<IllegalStateException> error = new AtomicReference<>();
        Thread caller = new Thread(() -> {
            try {
                TestCommand.run("probe replica", waitingProcess(pid), Duration.ofMinutes(1));
            } catch (IllegalStateException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    error.set(ex);
                }
            }
        });
        caller.start();
        try {
            Await.until(Duration.ofSeconds(5), "子进程就绪", () -> Files.exists(pid), Boolean.TRUE::equals);
        } finally {
            caller.interrupt();
            caller.join(TimeUnit.SECONDS.toMillis(5));
        }
        assertThat(caller.isAlive()).isFalse();
        assertThat(error.get()).hasMessage("probe replica 被中断");
        assertReaped(pid);
    }
}
