package com.fairdrop.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;

@Component
public class InternalCredential {
    private final String token;

    public InternalCredential(
            @Value("${fairdrop.ai.internal-token:${FAIRDROP_AI_INTERNAL_TOKEN:}}")
                    String configured) {
        if (configured.isBlank()) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } else token = configured;
    }

    public String childToken() {
        return token;
    }

    public void require(String presented) {
        if (presented == null
                || !MessageDigest.isEqual(
                        token.getBytes(StandardCharsets.UTF_8),
                        presented.getBytes(StandardCharsets.UTF_8)))
            throw BizException.unauthorized("内部请求未认证");
    }
}
