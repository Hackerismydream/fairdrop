package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

import com.fairdrop.registration.broker.BrokerConfirmPublisher;
import io.lettuce.core.RedisCommandTimeoutException;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DirtiesContext
@TestPropertySource(properties = {"spring.mvc.async.request-timeout=200ms", "fairdrop.registration.confirm-timeout=100ms"})
class AsyncRegistrationFailureIntegrationTest extends RegistrationTestBase {
    @MockitoBean BrokerConfirmPublisher publisher;

    @Test
    void exceptionalFutureIsClassifiedOnRedispatch() {
        when(publisher.publish(any(), anyLong())).thenReturn(CompletableFuture.failedFuture(
                new QueryTimeoutException("redis", new RedisCommandTimeoutException("command"))));
        Response r = register(verifiedUser(), openDrop());
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.text("code")).isEqualTo("SERVICE_BUSY");
        assertThat(r.retryAfter()).isEqualTo("1");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void servletTimeoutHasItsOwnCode(CapturedOutput output) {
        when(publisher.publish(any(), anyLong())).thenReturn(new CompletableFuture<>());
        Response r = register(verifiedUser(), openDrop());
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.text("code")).isEqualTo("ASYNC_TIMEOUT");
        assertThat(output.getAll().lines()).anyMatch(line -> line.contains(" ERROR ")
                && line.contains("异步请求超时 POST /api/drops/{dropId}/registrations"));
        assertThat(r.retryAfter()).isEqualTo("1");
    }
}
