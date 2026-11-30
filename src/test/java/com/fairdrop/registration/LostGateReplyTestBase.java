package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fairdrop.registration.broker.BrokerConfirmPublisher;
import com.fairdrop.support.Toxiproxy;
import io.lettuce.core.RedisCommandTimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DirtiesContext
abstract class LostGateReplyTestBase extends RegistrationTestBase {
    @MockitoSpyBean RegistrationGate registrationGate;
    @MockitoSpyBean BrokerConfirmPublisher publisher;

    protected static QueryTimeoutException timeout() {
        return new QueryTimeoutException("redis", new RedisCommandTimeoutException("command"));
    }

    protected void checkLostReply(boolean delayRedisReply, Integer... expectedStatuses) {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        gate.warm(dropMapper.selectById(drop.id()));
        // Redis 重启后脚本缓存为空，先让另一个发售走一次 EVALSHA → EVAL。
        TestDrop warmup = openDrop();
        gate.tryAccept(dropMapper.selectById(warmup.id()), user.id(), warmup.skuId(), AckMode.BROKER_CONFIRM);

        doAnswer(call -> {
            if (delayRedisReply) {
                Toxiproxy.addDownstreamLatency(Toxiproxy.REDIS_APP_PROXY, "gate-latency", 2500);
                try {
                    return call.callRealMethod();
                } finally {
                    Toxiproxy.removeToxic(Toxiproxy.REDIS_APP_PROXY, "gate-latency");
                }
            }
            call.callRealMethod();
            throw timeout();
        }).doCallRealMethod().when(registrationGate).tryAccept(any(), anyLong(), anyLong(), any());

        AtomicReference<RegistrationGate.FirstAccept> first = new AtomicReference<>();
        RetryTrace trace = retryRegistration(user, drop, r -> {
            if (r.status() == 503 || r.status() == 202) {
                assertThat(gate.isMarked(drop.id(), user.id())).isTrue();
                assertThat(dbCount(drop)).isZero();
                verify(publisher, never()).publish(any(), anyLong());
            }
            if (r.status() == 503) {
                assertThat(r.text("code")).isEqualTo("SERVICE_BUSY");
                first.set(gate.firstAccept(drop.id(), user.id()));
            }
        });
        assertThat(trace.attempts()).extracting(Response::status).containsExactly(expectedStatuses);
        assertThat(trace.last().text("status")).isEqualTo("REGISTERED");
        Registration row = awaitRow(drop, user);
        assertThat(dbCount(drop)).isOne();
        assertThat(gate.bitCount(drop.id())).isOne();
        assertThat(row.getSkuId()).isEqualTo(first.get().skuId());
        assertThat(row.getAcceptedAt()).isEqualTo(gate.toBusinessTime(first.get().acceptedAtMs()));
    }
}
