package com.fairdrop.auth.sms;

import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.dysmsapi20170525.models.*;
import com.fairdrop.common.BizException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AliyunSmsGatewayTest {
    private final Client provider = mock(Client.class);
    private final SmsGateway gateway = new AliyunSmsGateway(provider, "signature", "template");

    @Test
    void sendsApprovedTemplateAndPreservesLeadingZero() throws Exception {
        when(provider.sendSms(any())).thenReturn(
                new SendSmsResponse().setBody(new SendSmsResponseBody().setCode("OK")));
        gateway.sendLoginCode("17000000001", "012345");
        var request = ArgumentCaptor.forClass(SendSmsRequest.class);
        verify(provider).sendSms(request.capture());
        assertThat(request.getValue().phoneNumbers).isEqualTo("17000000001");
        assertThat(request.getValue().templateCode).isEqualTo("template");
        assertThat(request.getValue().signName).isEqualTo("signature");
        assertThat(request.getValue().templateParam).isEqualTo("{\"code\":\"012345\"}");
        assertThat(gateway.echoesCodeToClient()).isFalse();
    }

    @Test
    void rejectsBusinessFailureAndTransportExceptionWithoutDisclosingRequest() throws Exception {
        when(provider.sendSms(any())).thenReturn(
                new SendSmsResponse().setBody(new SendSmsResponseBody().setCode("LIMIT")))
                .thenThrow(new Exception("sensitive request detail"));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> gateway.sendLoginCode("17000000001", "012345"))
                    .isInstanceOfSatisfying(BizException.class, e -> {
                        assertThat(e.code()).isEqualTo("SMS_SEND_FAILED");
                        assertThat(e.status().value()).isEqualTo(503);
                        assertThat(e.getMessage()).doesNotContain("012345", "sensitive", "17000000001");
                    }).hasNoCause();
        }
    }
}
