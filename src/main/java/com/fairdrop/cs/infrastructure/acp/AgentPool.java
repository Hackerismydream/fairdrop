package com.fairdrop.cs.infrastructure.acp;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.common.*;
import com.fairdrop.cs.application.*;
import com.fairdrop.cs.domain.*;
import com.fasterxml.jackson.databind.*;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.URI;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

@Component
public class AgentPool implements AgentGateway {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AgentPool.class);
    private final CsProperties props;
    private final CsProperties.Agent config;
    private final InternalPort port;
    private final InternalCredential credential;
    private final CsRepository repo;
    private final ObjectProvider<MountTransports> transports;
    private final ObjectProvider<CsTurnService> turns;
    private final ObjectMapper json;
    private final DataSourceProperties db;
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "cs-pool-timer"));
    private final ExecutorService workers =
            Executors.newCachedThreadPool(r -> new Thread(r, "cs-process"));

    private static final class ProcessSlot {
        final int index;
        int starts, failures;
        Process process;
        AcpConnection rpc;
        String status = "DOWN";
        Integer code;
        String exit;

        ProcessSlot(int index) {
            this.index = index;
        }
    }

    private static final class Attachment {
        final ProcessSlot slot;
        final CsSession session;
        final String id;
        final String hash;
        Claim claim;
        boolean active;
        boolean cancelRequested;
        boolean turnWarning;
        long last = System.nanoTime();
        int closeFailures;

        Attachment(ProcessSlot slot, CsSession session, String id, String hash) {
            this.hash = hash;
            this.slot = slot;
            this.session = session;
            this.id = id;
        }
    }

    private final List<ProcessSlot> slots = new ArrayList<>();
    private final Map<String, Attachment> routes = new HashMap<>();

    private record Pending(ProcessSlot slot, Process generation) {}

    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, Integer> resumeErrors = new HashMap<>();
    private Path root, cwd;
    private FileChannel channel;
    private FileLock lock;
    private volatile boolean ready, closing;

    public AgentPool(
            CsProperties props,
            InternalPort port,
            InternalCredential credential,
            CsRepository repo,
            ObjectProvider<CsTurnService> turns,
            DataSourceProperties db,
            ObjectMapper json,
            AiProperties ai,
            ObjectProvider<MountTransports> transports) {
        this.transports = transports;
        this.props = props;
        config = props.agent();
        this.port = port;
        this.credential = credential;
        this.repo = repo;
        this.turns = turns;
        this.db = db;
        this.json = json;
        if (props.enabled()
                && (config.leaseWait().compareTo(config.leaseDuration()) <= 0
                        || props.turnTimeout()
                                        .compareTo(
                                                ai.features().get(LlmFeature.CS_AGENT).deadline())
                                <= 0)) throw new IllegalArgumentException("客服超时或租约窗口无效");
        for (int i = 0; i < config.processes(); i++) slots.add(new ProcessSlot(i));
    }

    @EventListener
    public synchronized void start(WebServerInitializedEvent event) {
        if (!props.enabled() || ready || event.getApplicationContext().getServerNamespace() != null)
            return;
        try {
            root =
                    (config.workDir() != null
                                    ? config.workDir()
                                    : Path.of(
                                            System.getProperty("java.io.tmpdir"),
                                            "fairdrop-cs-" + event.getWebServer().getPort()))
                            .toAbsolutePath();
            Files.createDirectories(root);
            root = root.toRealPath();
            channel =
                    FileChannel.open(
                            root.resolve(".lock"),
                            StandardOpenOption.CREATE,
                            StandardOpenOption.WRITE);
            lock = channel.tryLock();
            if (lock == null) {
                LOG.error("客服工作目录正在使用");
                return;
            }
            cwd = Files.createDirectories(root.resolve("cwd"));
            Files.createDirectories(root.resolve("pids"));
            for (var slot : slots) cleanRecords(slot);
            turns.getObject().recover(true);
            ready = true;
            for (var slot : slots) workers.execute(() -> launch(slot));
        } catch (Exception e) {
            LOG.error("客服初始化失败 {}", e.getClass().getSimpleName());
        }
    }

    public boolean ownsDirectory() {
        return ready && !closing;
    }

    private Path home(ProcessSlot slot) {
        return root.resolve("slots/" + slot.index + "/home");
    }

    private Path record(ProcessSlot slot, boolean plugin) {
        return root.resolve("pids/" + slot.index + (plugin ? ".plugin" : "") + ".pid");
    }

    private void cleanRecords(ProcessSlot slot) throws Exception {
        for (boolean plugin : new boolean[] {false, true}) {
            Path file = record(slot, plugin);
            if (!Files.exists(file)) continue;
            try {
                var rec = json.readTree(file.toFile());
                var handle = ProcessHandle.of(rec.path("pid").asLong()).orElse(null);
                if (handle == null) continue;
                Path expected = home(slot);
                var info = handle.info();
                String arg =
                        expected.resolve("node_modules/@deepseek-ai/dsh/lib/bin.js").toString();
                if (expected.toString().equals(rec.path("home").asText())
                        && info.startInstant()
                                .map(at -> at.toString().equals(rec.path("start").asText()))
                                .orElse(false)
                        && Arrays.asList(info.arguments().orElse(new String[0])).contains(arg))
                    terminate(handle);
                else LOG.warn("跳过身份不符的客服进程记录 slot={}", slot.index);
            } catch (IOException e) {
                LOG.warn("无效进程记录 slot={}", slot.index);
            }
        }
    }

    private void writeRecord(ProcessSlot slot, Process p) throws Exception {
        Path file = record(slot, false);
        Path tmp = Files.createTempFile(file.getParent(), "pid-", ".tmp");
        json.writeValue(
                tmp.toFile(),
                Map.of(
                        "pid",
                        p.pid(),
                        "start",
                        p.info().startInstant().orElseThrow().toString(),
                        "home",
                        home(slot).toString()));
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private Path node() {
        Path p = Path.of(config.node());
        if (p.isAbsolute()) return p;
        return Arrays.stream(System.getenv("PATH").split(File.pathSeparator))
                .map(s -> Path.of(s, config.node()))
                .filter(Files::isExecutable)
                .findFirst()
                .orElseThrow();
    }

    private ProcessBuilder builder(ProcessSlot slot) throws IOException {
        Path home = Files.createDirectories(home(slot)),
                project = config.projectDir().toAbsolutePath();
        boolean fake = config.command() != null && !config.command().isEmpty();
        if (!fake) {
            for (String dir : List.of("node_modules", "dist")) {
                if (!Files.isDirectory(project.resolve(dir))) throw new IOException("客服依赖未安装");
                if (!Files.exists(home.resolve(dir)))
                    Files.createSymbolicLink(home.resolve(dir), project.resolve(dir));
            }
            String prompt =
                    Files.readString(
                            project.resolve("prompts/cs-agent-" + config.promptVersion() + ".md"));
            String patch =
                    Files.readString(project.resolve("cordis.patch.yml"))
                            .replace("FAIRDROP_PERSONA", json.writeValueAsString(prompt));
            Files.writeString(home.resolve("cordis.patch.yml"), patch);
        }
        Path executable = fake ? Path.of(config.command().get(0)).toAbsolutePath() : node();
        var pb =
                new ProcessBuilder(
                        fake
                                ? config.command()
                                : List.of(
                                        executable.toString(),
                                        home.resolve("node_modules/@deepseek-ai/dsh/lib/bin.js")
                                                .toString(),
                                        "--profile",
                                        "acp"));
        pb.directory(cwd.toFile());
        var env = pb.environment();
        env.clear();
        env.put("TZ", "Asia/Shanghai");
        env.put("PATH", executable.getParent().toString());
        env.put("HOME", home.toString());
        env.put("DSH_HOME", home.toString());
        env.put("DSH_TELEMETRY_DISABLED", "1");
        env.put("FAIRDROP_CS_JAVA_PID", Long.toString(ProcessHandle.current().pid()));
        env.put("DEEPSEEK_BASE_URL", "http://127.0.0.1:" + port.port() + "/internal/ai");
        env.put("DEEPSEEK_API_KEY", credential.childToken());
        URI uri = URI.create(db.determineUrl().substring(5));
        env.put("FAIRDROP_CS_DB_HOST", uri.getHost());
        env.put("FAIRDROP_CS_DB_PORT", Integer.toString(uri.getPort() < 0 ? 3306 : uri.getPort()));
        env.put("FAIRDROP_CS_DB_NAME", uri.getPath().substring(1));
        env.put("FAIRDROP_CS_DB_USER", db.determineUsername());
        env.put("FAIRDROP_CS_DB_PASSWORD", db.determinePassword());
        env.put("FAIRDROP_CS_PROCESS_ID", slot.index + "-" + slot.starts);
        env.put("FAIRDROP_CS_LEASE_MS", "" + config.leaseDuration().toMillis());
        env.put("FAIRDROP_CS_LEASE_WAIT_MS", "" + config.leaseWait().toMillis());
        env.put("FAIRDROP_CS_MAX_STEPS_PER_TURN", "" + config.maxStepsPerTurn());
        env.put("FAIRDROP_CS_MAX_SESSION_TOKENS", "" + config.maxSessionTokens());
        env.put("FAIRDROP_CS_CACHE_READ_WEIGHT", "" + config.cacheReadWeight());
        env.put("FAIRDROP_CS_PROMPT_VERSION", config.promptVersion());
        return pb;
    }

    private void launch(ProcessSlot slot) {
        Process process = null;
        try {
            synchronized (this) {
                if (closing || slot.process != null) return;
                slot.status = "STARTING";
                slot.starts++;
                var builder = builder(slot);
                LOG.info(
                        "客服进程启动 slot={} command={}",
                        slot.index,
                        builder.command().stream()
                                .map(v -> Path.of(v).getFileName().toString())
                                .toList());
                process = builder.start();
                Process started = process;
                workers.execute(() -> forwardDiagnostics(slot.index, started));
                slot.process = process;
                writeRecord(slot, process);
                slot.rpc = new AcpConnection(process, json);
            }
            var result =
                    slot.rpc
                            .request(
                                    "initialize",
                                    Map.of("protocolVersion", 1, "clientCapabilities", Map.of()))
                            .get(config.initializeTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!result.at("/agentCapabilities/sessionCapabilities").has("resume")
                    || !result.at("/agentCapabilities/sessionCapabilities").has("close"))
                throw new IOException("ACP 能力不足");
            synchronized (this) {
                if (slot.process == process && !closing) {
                    slot.status = "UP";
                    slot.failures = 0;
                }
            }
            process.onExit().thenAcceptAsync(p -> down(slot, p), workers);
            Process generation = process;
            slot.rpc.endOfStream.thenRunAsync(
                    () -> {
                        synchronized (this) {
                            if (closing || slot.process != generation || !generation.isAlive())
                                return;
                            retire(slot);
                        }
                        terminate(generation.toHandle());
                    },
                    workers);
        } catch (Exception e) {
            LOG.warn("客服槽位启动失败 slot={} type={}", slot.index, e.getClass().getSimpleName());
            if (process != null) terminate(process.toHandle());
            down(slot, process);
        }
    }

    private static void forwardDiagnostics(int slot, Process process) {
        var log = org.slf4j.LoggerFactory.getLogger("cs.agent." + slot);
        try (var lines = process.errorReader(java.nio.charset.StandardCharsets.UTF_8)) {
            for (String line; (line = lines.readLine()) != null; ) {
                // Plugin errors can embed an entire request. Log only recognized diagnostic fields.
                var fields =
                        java.util.regex.Pattern.compile(
                                        "\\b(?:ERR_[A-Z_]+|ECONNREFUSED|ETIMEDOUT|MODULE_NOT_FOUND|SessionOwnershipLostError|SyntaxError|TypeError|RangeError)\\b")
                                .matcher(line)
                                .results()
                                .map(java.util.regex.MatchResult::group)
                                .distinct()
                                .limit(4)
                                .toList();
                log.info("dsh stderr {}", fields.isEmpty() ? "[诊断内容已隐藏]" : fields);
            }
        } catch (IOException ignored) {
            // The process may already have closed its descriptor.
        }
    }

    private synchronized void down(ProcessSlot slot, Process process) {
        if (slot.process != process) return;
        retire(slot);
        slot.process = null;
        slot.exit = Instant.now().toString();
        slot.code = process != null && !process.isAlive() ? process.exitValue() : null;
        if (slot.rpc != null) slot.rpc.close();
        pending.values().removeIf(p -> p.slot == slot && p.generation == process);
        for (var a : new ArrayList<>(routes.values()))
            if (a.slot == slot) {
                routes.remove(a.session.sessionNo());
                if (!closing) workers.execute(() -> revokeStored(a.session.id(), a.hash));
            }
        if (!closing)
            timer.schedule(
                    () -> workers.execute(() -> launch(slot)),
                    Math.min(
                            config.restartBackoffMax().toSeconds(),
                            1L << Math.min(5, slot.failures++)),
                    TimeUnit.SECONDS);
    }

    private void retire(ProcessSlot slot) {
        slot.status = "DOWN";
        var attachments = routes.values().stream().filter(a -> a.slot == slot).toList();
        for (var a : attachments) if (a.active) a.claim.crash();
        for (var a : attachments) transports.ifAvailable(t -> t.revoke(a.hash));
    }

    private void stopGeneration(ProcessSlot slot) {
        if (!"UP".equals(slot.status)) return;
        retire(slot);
        Process generation = slot.process;
        workers.execute(() -> terminate(generation.toHandle()));
    }

    private void revoke(long id, String hash) {
        transports.ifAvailable(t -> t.revoke(hash));
        revokeStored(id, hash);
    }

    private void revokeStored(long id, String hash) {
        try {
            repo.revoke(id, hash);
        } catch (RuntimeException failure) {
            LOG.warn("客服挂载令牌待撤销 sessionId={} type={}", id, failure.getClass().getSimpleName());
            if (!closing)
                timer.schedule(
                        () -> workers.execute(() -> revokeStored(id, hash)), 1, TimeUnit.SECONDS);
        }
    }

    // A late mount still owns capacity and its write lease until close or process exit.
    private void closeLate(ProcessSlot slot, CsSession s, CompletableFuture<JsonNode> reply) {
        var mount = new Pending(slot, slot.process);
        pending.put(s.sessionNo(), mount);
        var conn = slot.rpc;
        reply.thenCompose(
                        value ->
                                conn.request(
                                        "session/close",
                                        Map.of(
                                                "sessionId",
                                                s.dshSessionId() == null
                                                        ? value.required("sessionId").asText()
                                                        : s.dshSessionId())))
                .orTimeout(5, TimeUnit.SECONDS)
                .whenCompleteAsync(
                        (ignored, error) -> {
                            synchronized (this) {
                                if (pending.get(s.sessionNo()) != mount
                                        || slot.process != mount.generation) return;
                                if (error == null) pending.remove(s.sessionNo());
                                else stopGeneration(slot);
                            }
                        },
                        workers);
    }

    @Override
    public synchronized Claim attach(CsSession s) {
        if (!ownsDirectory() || pending.containsKey(s.sessionNo()))
            throw BizException.serviceBusy(2);
        var old = routes.get(s.sessionNo());
        if (old != null) {
            if (!old.slot.status.equals("UP")) throw BizException.serviceBusy(2);
            if (old.active) throw BizException.conflict("CS_TURN_IN_PROGRESS", "正在回答");
            old.active = true;
            old.cancelRequested = false;
            return old.claim = new Claim(s.sessionNo());
        }
        var available =
                SessionPlacement.select(
                        slots.stream()
                                .map(
                                        v ->
                                                new SessionPlacement.Candidate(
                                                        v.index,
                                                        count(v),
                                                        config.maxSessionsPerProcess(),
                                                        v.status.equals("UP")))
                                .toList());
        ProcessSlot slot;
        if (available.isEmpty()) {
            var oldest =
                    routes.values().stream()
                            .filter(a -> !a.active && a.slot.status.equals("UP"))
                            .min(Comparator.comparingLong(a -> a.last))
                            .orElseThrow(() -> BizException.serviceBusy(2));
            slot = oldest.slot;
            detach(oldest.session);
            if (routes.containsKey(oldest.session.sessionNo())) throw BizException.serviceBusy(2);
        } else slot = slots.get(available.getAsInt());
        String token = CsIds.token();
        String hash = CsIds.hash(token);
        repo.token(s.id(), hash);
        transports.ifAvailable(t -> t.activate(hash));
        var mcp =
                Map.of(
                        "type",
                        "http",
                        "name",
                        "fairdrop",
                        "url",
                        "http://127.0.0.1:" + port.port() + "/internal/cs/mcp",
                        "headers",
                        List.of(Map.of("name", "Authorization", "value", "Bearer " + token)));
        Map<String, Object> params =
                new HashMap<>(Map.of("cwd", cwd.toString(), "mcpServers", List.of(mcp)));
        boolean resume = s.dshSessionId() != null;
        if (resume) params.put("sessionId", s.dshSessionId());
        var request = slot.rpc.request(resume ? "session/resume" : "session/new", params);
        try {
            var reply = request.get(config.resumeTimeout().toMillis(), TimeUnit.MILLISECONDS);
            String id = resume ? s.dshSessionId() : reply.required("sessionId").asText();
            if (!repo.attached(s.id(), id)) throw new IOException("会话已关闭");
            var a = new Attachment(slot, s, id, hash);
            a.active = true;
            routes.put(s.sessionNo(), a);
            resumeErrors.remove(s.sessionNo());
            return a.claim = new Claim(s.sessionNo());
        } catch (Exception e) {
            if (!(e instanceof ExecutionException)) closeLate(slot, s, request);
            revoke(s.id(), hash);
            String cause = e.getCause() == null ? "" : e.getCause().getMessage();
            if (resume && e instanceof TimeoutException) {
                LOG.warn("客服恢复超时 session={}", s.sessionNo());
            } else if (resume
                    && !"lease unavailable".equals(cause)
                    && ("not resumable".equals(cause)
                            || resumeErrors.merge(s.sessionNo(), 1, Integer::sum) >= 3)) {
                resumeErrors.remove(s.sessionNo());
                repo.change(s.id(), "ACTIVE", "CLOSED", "LOST", null);
                throw BizException.conflict("CS_SESSION_LOST", "这个对话没法继续了");
            }
            throw BizException.serviceBusy(2);
        }
    }

    private int count(ProcessSlot s) {
        return (int)
                (routes.values().stream().filter(a -> a.slot == s).count()
                        + pending.values().stream().filter(a -> a.slot == s).count());
    }

    @Override
    public synchronized void releaseClaim(CsSession session) {
        var attachment = routes.get(session.sessionNo());
        if (attachment == null) return;
        attachment.active = false;
        detach(session);
    }

    @Override
    public synchronized CompletableFuture<String> prompt(
            Claim claim, String text, Consumer<Event> listener) {
        var a = routes.get(claim.sessionNo);
        if (a == null || a.claim != claim || !a.slot.status.equals("UP"))
            return CompletableFuture.failedFuture(new EOFException());
        if (a.cancelRequested) {
            a.active = false;
            return CompletableFuture.completedFuture("cancelled");
        }
        var conn = a.slot.rpc;
        // Fast reader only queues events. Complete the prompt after the last queued update.
        var tail =
                new java.util.concurrent.atomic.AtomicReference<>(
                        CompletableFuture.<Void>completedFuture(null));
        conn.listen(
                a.id,
                e -> tail.updateAndGet(f -> f.thenRunAsync(() -> listener.accept(e), workers)));
        return conn.request(
                        "session/prompt",
                        Map.of(
                                "sessionId",
                                a.id,
                                "prompt",
                                List.of(Map.of("type", "text", "text", text))))
                .thenCompose(
                        result -> tail.get().thenApply(v -> result.path("stopReason").asText()))
                .whenCompleteAsync(
                        (v, e) -> {
                            synchronized (this) {
                                conn.unlisten(a.id);
                                a.active = false;
                                a.last = System.nanoTime();
                            }
                        },
                        workers);
    }

    public synchronized void cancel(CsSession s) {
        var a = routes.get(s.sessionNo());
        if (a != null) {
            a.cancelRequested = true;
            a.slot.rpc.notify("session/cancel", Map.of("sessionId", a.id));
        }
    }

    public synchronized void detach(CsSession s) {
        var a = routes.get(s.sessionNo());
        if (a == null || a.active) return;
        try {
            a.slot.rpc.request("session/close", Map.of("sessionId", a.id)).get(5, TimeUnit.SECONDS);
            routes.remove(s.sessionNo());
            revoke(s.id(), a.hash);
        } catch (Exception e) {
            if (++a.closeFailures >= 3) stopGeneration(a.slot);
        }
    }

    public synchronized boolean expire(Claim claim) {
        var a = routes.get(claim.sessionNo);
        if (a == null
                || a.claim != claim
                || !a.active
                || !a.slot.status.equals("UP")
                || !claim.expire()) return false;
        cancel(a.session);
        return true;
    }

    public synchronized void recycle(Claim claim) {
        var a = routes.get(claim.sessionNo);
        if (a != null && a.claim == claim && a.active && claim.end() == Claim.End.TIMEOUT)
            stopGeneration(a.slot);
    }

    public synchronized void detachIdle() {
        for (var a : List.copyOf(routes.values()))
            if (!a.active && System.nanoTime() - a.last > config.idleDetach().toNanos())
                detach(a.session);
    }

    public synchronized int attachedAtTurn(String no) {
        var a = routes.get(no);
        return a == null ? 0 : a.session.turns();
    }

    public synchronized void observeTurn(String no, int turn, int pluginTurn) {
        var attachment = routes.get(no);
        if (attachment != null
                && !attachment.turnWarning
                && turn - attachment.session.turns() != pluginTurn) {
            attachment.turnWarning = true;
            LOG.warn(
                    "客服挂载轮次差异 session={} turn={} attachedAtTurn={} pluginTurn={}",
                    no,
                    turn,
                    attachment.session.turns(),
                    pluginTurn);
        }
    }

    public synchronized List<Slot> slots() {
        return slots.stream()
                .map(
                        s ->
                                new Slot(
                                        s.index,
                                        s.status,
                                        s.process == null ? null : s.process.pid(),
                                        count(s),
                                        (int)
                                                routes.values().stream()
                                                        .filter(a -> a.slot == s && a.active)
                                                        .count(),
                                        Math.max(0, s.starts - 1),
                                        s.exit,
                                        s.code))
                .toList();
    }

    static void terminate(ProcessHandle root) {
        terminate(root, root.descendants().toList());
    }

    private static void terminate(ProcessHandle root, List<ProcessHandle> children) {
        children.forEach(ProcessHandle::destroy);
        root.destroy();
        try {
            CompletableFuture.allOf(
                            java.util.stream.Stream.concat(
                                            children.stream(), java.util.stream.Stream.of(root))
                                    .map(ProcessHandle::onExit)
                                    .toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            children.stream()
                    .filter(ProcessHandle::isAlive)
                    .forEach(ProcessHandle::destroyForcibly);
            if (root.isAlive()) root.destroyForcibly();
            for (var child : children) child.onExit().join();
            root.onExit().join();
        }
    }

    @PreDestroy
    synchronized void shutdown() {
        closing = true;
        ready = false;
        timer.shutdownNow();
        // A graceful stdin close may let the root exit before its descendants.
        var children = new HashMap<ProcessSlot, List<ProcessHandle>>();
        for (var slot : slots)
            if (slot.process != null) children.put(slot, slot.process.descendants().toList());
        var closes = new ArrayList<CompletableFuture<?>>();
        for (var a : List.copyOf(routes.values())) {
            if (a.slot.rpc != null)
                closes.add(a.slot.rpc.request("session/close", Map.of("sessionId", a.id)));
            try {
                revoke(a.session.id(), a.hash);
            } catch (RuntimeException e) {
                LOG.warn(
                        "客服关闭时令牌撤销未完成 session={} type={}",
                        a.session.sessionNo(),
                        e.getClass().getSimpleName());
            }
        }
        try {
            CompletableFuture.allOf(closes.toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception failure) {
            LOG.warn("客服关闭会话未全部完成 type={}", failure.getClass().getSimpleName());
        }
        for (var slot : children.keySet()) if (slot.rpc != null) slot.rpc.close();
        try {
            CompletableFuture.allOf(
                            children.keySet().stream()
                                    .map(slot -> slot.process.onExit())
                                    .toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // The snapshots below still identify detached descendants.
        }
        children.forEach((slot, members) -> terminate(slot.process.toHandle(), members));
        workers.shutdownNow();
        try {
            if (lock != null) lock.release();
            if (channel != null) channel.close();
        } catch (IOException ignored) {
        }
    }
}
