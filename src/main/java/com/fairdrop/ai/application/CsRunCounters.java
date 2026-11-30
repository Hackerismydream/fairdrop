package com.fairdrop.ai.application;

import com.fairdrop.common.BizException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.*;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.file.*;

@Component
public class CsRunCounters {
    private final String run;
    private final Path file;
    private long count;

    public CsRunCounters(
            Environment env,
            @Value("${fairdrop.bench.cs.run-id:}") String id,
            @Value("${fairdrop.bench.cs.counter-dir:bench/results/local-cs-counters}") Path dir)
            throws IOException {
        run = env.acceptsProfiles(Profiles.of("bench")) ? id : "";
        if (!run.isEmpty() && !run.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("无效的 runId");
        file = dir.resolve(run + ".count");
        if (!run.isEmpty() && Files.exists(file))
            count = Long.parseLong(Files.readString(file).strip());
    }

    public synchronized long read(String id) {
        if (run.isEmpty() || !run.equals(id))
            throw BizException.notFound("RUN_NOT_FOUND", "没有登记本次运行");
        return count;
    }

    public synchronized void reused(String id) throws IOException {
        if (run.isEmpty() || !run.equals(id)) return;
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), run, ".tmp");
        Files.writeString(tmp, Long.toString(count + 1));
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        count++;
    }
}
