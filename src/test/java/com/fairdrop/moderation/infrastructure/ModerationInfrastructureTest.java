package com.fairdrop.moderation.infrastructure;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.*;
import com.fairdrop.moderation.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

class ModerationInfrastructureTest {
    @ParameterizedTest
    @EnumSource(LlmStatus.class)
    void gatewayStatusesAndLabels(LlmStatus status) throws Exception {
        LlmGateway gateway = mock(LlmGateway.class);
        var output =
                status == LlmStatus.OK
                        ? new ObjectMapper()
                                .readTree(
                                        "{\"verdict\":\"UNSURE\",\"categories\":[\"OTHER\"],\"evasion\":[\"EMOJI\"]}")
                        : null;
        when(gateway.call(any()))
                .thenReturn(new LlmResult(status, output, 12L, "v1", 1, 84, 36L, null, false));
        var request = new PostJudge.Request("41", 2, "COMMENT", "盒子", null);
        var result = new GatewayPostJudge(gateway).judge(request);
        assertThat(result.status()).isEqualTo(status.name());
        assertThat(result.id()).isEqualTo(12L);
        if (status == LlmStatus.OK) {
            assertThat(result.verdict()).isEqualTo("UNSURE");
            assertThat(result.categories()).containsExactly("OTHER");
            assertThat(result.evasion()).containsExactly("EMOJI");
        } else {
            assertThat(result.verdict()).isNull();
        }
        var call = ArgumentCaptor.forClass(LlmRequest.class);
        verify(gateway).call(call.capture());
        assertThat(call.getValue().callKey()).isEqualTo("POST:41:2");
    }

    @Test
    void rateChangesWithClockAndSleeper() throws Exception {
        var ms = new AtomicLong();
        Clock time =
                new Clock() {
                    public ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    public Clock withZone(ZoneId zone) {
                        return this;
                    }

                    public Instant instant() {
                        return Instant.ofEpochMilli(ms.get());
                    }
                };
        var gate = new TokenBucketRateGate(time, ms::addAndGet);
        for (int rate : List.of(2, 20)) {
            gate.setRate(rate);
            var permits = new HashMap<Long, Integer>();
            for (int i = 0; i < 4 * rate; i++) {
                gate.awaitPermit();
                permits.merge(ms.get() / 1000, 1, Integer::sum);
            }
            assertThat(permits.values()).allMatch(v -> v <= rate);
        }
    }
}
