package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

import com.fairdrop.support.Await;
import com.fairdrop.support.Toxiproxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@Tag("slow")
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class ReadOnlyRegistrationSlowTest extends RegistrationTestBase {
    @MockitoSpyBean RegistrationGate registrationGate;

    @Test
    void writesOnReplicaPreserveIdentityButRejectRegistration(CapturedOutput output) {
        awaitReplicaLinked();
        TestUser user = verifiedUser();
        TestDrop drop = openDrop();
        gate.warm(dropMapper.selectById(drop.id()));
        String masterId = runIdOf(MASTER);
        String replicaId = runIdOf(REPLICA);
        Await.until(Duration.ofSeconds(30), "token 和登记窗口复制到从节点",
                remaining -> docker(remaining, "exec", REPLICA, "redis-cli", "-n", "1", "EXISTS",
                        "login:token:" + user.token(), RegistrationKeys.window(drop.id())).trim(), "2"::equals);
        doAnswer(call -> {
            try {
                return call.callRealMethod();
            } catch (RuntimeException ex) {
                List<String> chain = new ArrayList<>();
                Throwable root = ex;
                for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                    chain.add(cause.getClass().getSimpleName());
                    root = cause;
                }
                System.out.println("只读节点异常链 " + String.join(" → ", chain) + ": " + root.getMessage());
                throw ex;
            }
        }).when(registrationGate).tryAccept(any(), anyLong(), anyLong(), any());
        try {
            Toxiproxy.pointTo(Toxiproxy.REDIS_APP_PROXY, Toxiproxy.REDIS_REPLICA_UPSTREAM);
            Await.until(Duration.ofSeconds(30), "应用连到只读节点", this::runIdOrNull, replicaId::equals);
            Response r = register(user, drop);
            assertThat(r.status()).isEqualTo(503);
            assertThat(r.text("code")).isEqualTo("SERVICE_BUSY");
            assertThat(r.retryAfter()).isEqualTo("1");
            var warns = output.getAll().lines().filter(line -> line.contains(" WARN ")
                    && line.contains("依赖暂时不可用 redis POST /api/drops/{dropId}/registrations recognized=RedisReadOnlyException"))
                    .toList();
            assertThat(warns).anyMatch(line -> line.contains("at=com.fairdrop.auth.TokenStore.findAndRefresh"))
                    .anyMatch(line -> line.contains("at=com.fairdrop.registration.RegistrationGate.run"));
        } finally {
            Toxiproxy.restoreRedisApp();
            Await.until(Duration.ofSeconds(30), "应用连回主节点", this::runIdOrNull, masterId::equals);
        }
    }
}
