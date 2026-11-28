package com.fairdrop.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 在 docker compose 的 rabbitmq 容器里执行 rabbitmqctl，用来触发和解除内存告警。
 * 内存告警期间 broker 会阻塞所有发消息的连接，这是 Toxiproxy 模拟不出来的。
 *
 * <p>改的是共享的 broker：开发应用开着的话也会一起被阻塞。测试里一定要在 finally 里解除；
 * 每个测试上下文启动时 {@link RegistrationStateReset} 也会先解除一次。
 */
public final class RabbitBroker {

    /** docker compose 项目名 fairdrop、服务名 rabbitmq 对应的容器名。 */
    private static final String CONTAINER = "fairdrop-rabbitmq-1";

    private RabbitBroker() {
    }

    /** 把内存水位临时调到 1MB：broker 已经用掉的内存远超这个数，立刻触发内存告警。只改运行时，不改配置文件。 */
    public static void raiseMemoryAlarm() {
        rabbitmqctl("set_vm_memory_high_watermark", "absolute", "1MB");
    }

    /** 恢复配置文件里的水位（docker/rabbitmq/20-fairdrop.conf），告警随之解除。 */
    public static void clearMemoryAlarm() {
        rabbitmqctl("eval", "vm_memory_monitor:set_vm_memory_high_watermark("
                + "element(2, application:get_env(rabbit, vm_memory_high_watermark))).");
    }

    private static void rabbitmqctl(String... args) {
        List<String> command = new ArrayList<>(List.of("docker", "exec", CONTAINER, "rabbitmqctl", "-q"));
        command.addAll(List.of(args));
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("rabbitmqctl 超时: " + command);
            }
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.exitValue() != 0) {
                throw new IllegalStateException("rabbitmqctl 失败（" + p.exitValue() + "）: " + command + "\n" + output);
            }
        } catch (IOException e) {
            throw new IllegalStateException("执行 docker exec 失败（docker 在 PATH 里吗？）: " + command, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
