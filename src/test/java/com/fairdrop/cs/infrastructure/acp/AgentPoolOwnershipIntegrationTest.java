package com.fairdrop.cs.infrastructure.acp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.common.InternalCredential;
import com.fairdrop.common.InternalPort;
import com.fairdrop.cs.application.CsProperties;
import com.fairdrop.cs.application.CsTurnService;
import com.fairdrop.cs.domain.CsRepository;
import com.fairdrop.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.mock.env.MockEnvironment;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

class AgentPoolOwnershipIntegrationTest extends IntegrationTestBase {
    @Autowired AiProperties ai;
    @Autowired InternalPort port;
    @Autowired InternalCredential credential;
    @Autowired CsRepository repo;
    @Autowired ObjectProvider<CsTurnService> turns;
    @Autowired DataSourceProperties database;
    @Autowired ObjectMapper json;

    private AgentPool pool(Path dir) {
        var env =
                new MockEnvironment()
                        .withProperty("fairdrop.cs.enabled", "true")
                        .withProperty("fairdrop.cs.agent.work-dir", dir.toString())
                        .withProperty("fairdrop.cs.agent.processes", "1")
                        .withProperty(
                                "fairdrop.cs.agent.command[0]",
                                dir.resolve("uninstalled-agent").toString());
        var cfg = Binder.get(env).bind("fairdrop.cs", CsProperties.class).get();
        return new AgentPool(
                cfg, port, credential, repo, turns, database, json, ai, mock(ObjectProvider.class));
    }

    /** 替身进程，只用 JDK 的类，所以 classpath 只放 test-classes。 */
    public static class IdleChild {
        public static void main(String[] args) throws Exception {
            if (args.length == 0) {
                System.in.read();
                return;
            }
            var child = command().start();
            System.out.println(child.pid());
            System.out.flush();
            System.in.read();
        }

        /**
         * 命令行要短。Linux 上 JDK 只读 /proc/&lt;pid&gt;/cmdline 的一页（4096 字节），超过一页时 {@code arguments()}
         * 是空的，AgentPool 核对不了入口参数，会当成别人的进程跳过。测试的完整 classpath 有几十 KB，
         * 真实命令只有 node 和入口脚本，不会超。
         */
        static ProcessBuilder command(String... args) throws Exception {
            var classes = IdleChild.class.getProtectionDomain().getCodeSource().getLocation();
            var command =
                    new ArrayList<>(
                            List.of(
                                    Path.of(System.getProperty("java.home"), "bin/java").toString(),
                                    "-cp",
                                    Path.of(classes.toURI()).toString(),
                                    IdleChild.class.getName()));
            command.addAll(List.of(args));
            return new ProcessBuilder(command);
        }
    }

    @Test
    void bothRecordsRequireTheLiveStartTimeHomeAndExactArgument(@TempDir Path temporary)
            throws Exception {
        Path root = temporary.toRealPath(), home = root.resolve("slots/0/home");
        Path records = Files.createDirectories(root.resolve("pids"));
        Path entry = home.resolve("node_modules/@deepseek-ai/dsh/lib/bin.js");
        var parent = IdleChild.command(entry.toString()).start();
        var leaf = ProcessHandle.of(Long.parseLong(parent.inputReader().readLine())).orElseThrow();
        String start = parent.info().startInstant().orElseThrow().toString();
        var event = mock(WebServerInitializedEvent.class, RETURNS_DEEP_STUBS);
        var valid = Map.of("pid", parent.pid(), "start", start, "home", home.toString());
        try {
            assertThat(parent.info().arguments().orElseThrow())
                    .as("系统读得到替身进程的入口参数")
                    .contains(entry.toString());
            for (var invalid :
                    List.of(
                            Map.of(
                                    "pid",
                                    parent.pid(),
                                    "start",
                                    "1970-01-01T00:00:00Z",
                                    "home",
                                    home.toString()),
                            Map.of("pid", parent.pid(), "start", start, "home", root.toString()),
                            Map.of("pid", parent.pid()),
                            Map.of(
                                    "pid",
                                    leaf.pid(),
                                    "start",
                                    leaf.info().startInstant().orElseThrow().toString(),
                                    "home",
                                    home.toString()))) {
                for (var name : List.of("0.pid", "0.plugin.pid"))
                    json.writeValue(records.resolve(name).toFile(), invalid);
                var instance = pool(root);
                try {
                    instance.start(event);
                    assertThat(instance.ownsDirectory()).isTrue();
                    assertThat(parent.isAlive() && leaf.isAlive()).isTrue();
                } finally {
                    instance.shutdown();
                }
            }
            var first = pool(root);
            var other = pool(root);
            try {
                first.start(event);
                json.writeValue(records.resolve("0.plugin.pid").toFile(), valid);
                String before = Files.readString(records.resolve("0.plugin.pid"));
                other.start(event);
                assertThat(other.ownsDirectory()).isFalse();
                assertThat(other.slots().get(0).status()).isEqualTo("DOWN");
                assertThat(parent.isAlive() && leaf.isAlive()).isTrue();
                assertThat(Files.readString(records.resolve("0.plugin.pid"))).isEqualTo(before);
            } finally {
                other.shutdown();
                first.shutdown();
            }
            var owner = pool(root);
            try {
                owner.start(event);
                parent.onExit().get(5, TimeUnit.SECONDS);
                assertThat(leaf.isAlive()).isFalse();
            } finally {
                owner.shutdown();
            }
        } finally {
            if (leaf.isAlive()) leaf.destroyForcibly();
            if (parent.isAlive()) parent.destroyForcibly();
        }
    }
}
