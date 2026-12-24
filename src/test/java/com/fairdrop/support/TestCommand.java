package com.fairdrop.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 测试用子进程。诊断只用调用方提供的命令名和节点；参数、命令输出都可能含凭据。 */
public final class TestCommand {
    private TestCommand() {
    }

    public static String run(String label, List<String> command, Duration budget) {
        long deadline = System.nanoTime() + budget.toNanos();
        try {
            Path output = Files.createTempFile("fairdrop-command-", ".out");
            try {
                Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
                try {
                    if (!child.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                        throw new IllegalStateException(label + " 超时");
                    }
                    if (child.exitValue() != 0) {
                        throw new IllegalStateException(label + " 退出码 " + child.exitValue());
                    }
                    return Files.readString(output);
                } finally {
                    if (child.isAlive()) {
                        killAndWait(child);
                    }
                }
            } finally {
                Files.deleteIfExists(output);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(label + " 被中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("执行不了 " + label, e);
        }
    }

    private static void killAndWait(Process child) {
        child.destroyForcibly();
        boolean interrupted = false;
        while (child.isAlive()) {
            try {
                child.waitFor();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
