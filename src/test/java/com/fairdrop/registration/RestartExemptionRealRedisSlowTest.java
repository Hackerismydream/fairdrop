package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.support.Await;
import com.fairdrop.support.Toxiproxy;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * 重启豁免在真实的 Redis 上：真的重启主节点、真的把从节点提升成主节点。会动整套 compose 共用的 Redis，
 * 带 slow 标签，mvn test 默认不跑，用 make test-slow 跑（拿着 compose 锁）。
 * <ul>
 *   <li>重启主节点（docker restart，读自己的 AOF）：重启前预热、重启后才开放的发售豁免，确认后回 200；
 *       重启前已经开放的进核对模式；已截止的回 409 截止。最后等从节点重新连上；</li>
 *   <li>从节点 REPLICAOF NO ONE，redis-app 改指到它：发售在两个进程启动之后才开放，开放时间这一条拦不住，
 *       靠复制信息认出「当过从节点」，进核对模式。最后用 bench/restore-redis.sh 恢复主从和 Toxiproxy。</li>
 * </ul>
 * 开关在这里写明打开，不依赖 application.yml 的默认值。
 */
@Tag("slow")
@TestPropertySource(properties = "fairdrop.registration.verify.restart-exemption=true")
@DirtiesContext
class RestartExemptionRealRedisSlowTest extends RegistrationTestBase {

    private static final String MASTER = "fairdrop-redis-master-1";
    private static final String REPLICA = "fairdrop-redis-replica-1";

    @BeforeEach
    void topologyIsHealthy() {
        awaitReplicaLinked();
        assertRedisIsAFreshMaster();
    }

    @Test
    void restartedMaster_dropOpenedAfterTheRestartSkipsVerifyMode() {
        TestDrop closed = closedBeforeNow();
        TestDrop before = openedBeforeRedisStart();
        // 重启之前预热（窗口记的是旧进程），重启之后才开放
        long opensAt = gate.redisTimeMillis() + Duration.ofSeconds(30).toMillis();
        TestDrop after = createDrop(gate.toBusinessTime(opensAt), gate.toBusinessTime(opensAt).plusHours(1));
        for (TestDrop d : List.of(closed, before, after)) {
            gate.warm(dropMapper.selectById(d.id()));
        }
        String oldRunId = gate.currentRunId();
        assertThat(windowRunId(after)).isEqualTo(oldRunId);

        docker("restart", MASTER);
        String newRunId = awaitRedisBack(oldRunId);
        assertThat(redisStartedAtUpperMs()).as("重启花的时间超过了预留的 30 秒").isLessThanOrEqualTo(opensAt);
        // AOF 里读回来的窗口还记着旧进程
        assertThat(windowRunId(after)).isEqualTo(oldRunId);
        assertRedisIsAFreshMaster();

        Response c = register(verifiedUser(), closed);
        assertThat(c.status()).as("%s", c).isEqualTo(409);
        assertThat(c.text("code")).isEqualTo("REGISTRATION_CLOSED");
        assertThat(gate.isVerifying(closed.id())).isFalse();

        Response b = register(verifiedUser(), before);
        assertThat(b.status()).as("%s", b).isEqualTo(202);
        assertThat(gate.isVerifying(before.id())).isTrue();

        awaitRedisTimePast(gate.toBusinessTime(opensAt));
        Response a = register(verifiedUser(), after);
        assertThat(a.status()).as("%s", a).isEqualTo(200);
        assertThat(a.text("status")).isEqualTo("REGISTERED");
        assertThat(gate.isVerifying(after.id())).isFalse();
        assertThat(windowRunId(after)).isEqualTo(newRunId);

        awaitReplicaLinked();
    }

    @Test
    void promotedReplica_isRecognisedByItsReplicationInfo() {
        // 开放时间晚于主、从两个进程的启动：只靠开放时间分不出来，要看复制信息
        long opensAt = gate.redisTimeMillis() + Duration.ofSeconds(3).toMillis();
        TestDrop drop = createDrop(gate.toBusinessTime(opensAt), gate.toBusinessTime(opensAt).plusHours(1));
        gate.warm(dropMapper.selectById(drop.id()));
        String window = RegistrationKeys.window(drop.id());
        Await.until(Duration.ofSeconds(30), "登记窗口复制到从节点",
                () -> docker("exec", REPLICA, "redis-cli", "-n", "1", "EXISTS", window).trim(), "1"::equals);
        awaitRedisTimePast(gate.toBusinessTime(opensAt));
        String masterRunId = gate.currentRunId();

        try {
            docker("exec", REPLICA, "redis-cli", "REPLICAOF", "NO", "ONE");
            String replicaRunId = runIdOf(REPLICA);
            Toxiproxy.pointTo(Toxiproxy.REDIS_APP_PROXY, Toxiproxy.REDIS_REPLICA_UPSTREAM);
            Await.until(Duration.ofSeconds(30), "应用连到提升后的从节点", this::runIdOrNull, replicaRunId::equals);
            assertThat(replicaRunId).isNotEqualTo(masterRunId);
            assertThat(windowRunId(drop)).isEqualTo(masterRunId);

            Response r = register(verifiedUser(), drop);
            assertThat(r.status()).as("%s", r).isEqualTo(202);
            assertThat(gate.isVerifying(drop.id())).isTrue();
            assertThat(windowRunId(drop)).isEqualTo(replicaRunId);
        } finally {
            restoreRedis();
        }
        assertThat(Toxiproxy.state(Toxiproxy.REDIS_APP_PROXY).upstream()).isEqualTo(Toxiproxy.REDIS_MASTER_UPSTREAM);
        Await.until(Duration.ofSeconds(30), "应用连回主节点", this::runIdOrNull, masterRunId::equals);
    }

    // ---------- 工具 ----------

    /**
     * 等应用重新连上 Redis、连着的已经是新进程、AOF 也读完了，返回新进程的 run_id。
     * 读 AOF 期间 INFO 能执行，读写数据的命令回 LOADING，所以最后再读一次数据。
     */
    private String awaitRedisBack(String oldRunId) {
        return Await.until(Duration.ofSeconds(60), "Redis 重启完、读完 AOF、应用重新连上", () -> {
            String id = runIdOrNull();
            if (id == null || id.equals(oldRunId)) {
                return null;
            }
            try {
                redis.hasKey("reg:loaded-probe");
                return id;
            } catch (RuntimeException e) {
                return null;
            }
        }, id -> id != null);
    }

    private String runIdOrNull() {
        try {
            return gate.currentRunId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String runIdOf(String container) {
        return docker("exec", container, "redis-cli", "INFO", "server").lines()
                .filter(l -> l.startsWith("run_id:")).map(l -> l.substring("run_id:".length()).trim())
                .findFirst().orElseThrow();
    }

    private static void awaitReplicaLinked() {
        Await.until(Duration.ofSeconds(90), "从节点在复制主节点",
                () -> docker("exec", REPLICA, "redis-cli", "INFO", "replication"),
                info -> info.contains("role:slave") && info.contains("master_link_status:up"));
    }

    /** 主从、Toxiproxy 恢复原状（和切主演练之后一样）。make test-slow 拿着 compose 锁，脚本里再拿是重入。 */
    private static void restoreRedis() {
        run(List.of("bench/restore-redis.sh"), Duration.ofMinutes(3));
    }

    private static String docker(String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("docker"));
        cmd.addAll(List.of(args));
        return run(cmd, Duration.ofSeconds(90));
    }

    private static String run(List<String> cmd, Duration timeout) {
        try {
            Process p = new ProcessBuilder(cmd).directory(new File(System.getProperty("user.dir")))
                    .redirectErrorStream(true).start();
            boolean done = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!done) {
                p.destroyForcibly();
                throw new IllegalStateException(String.join(" ", cmd) + " 超时：" + out);
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException(String.join(" ", cmd) + " 退出码 " + p.exitValue() + "：" + out);
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("执行不了 " + cmd, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
