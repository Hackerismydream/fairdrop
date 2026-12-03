package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.payment.application.CallbackVerifier;

import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Profile("dev | test | bench")
@Component
public class MockSignature implements CallbackVerifier {
    private final SecretKeySpec key;

    public MockSignature(@Value("${fairdrop.payment.mock.secret:}") String configured) {
        byte[] bytes =
                configured.isEmpty()
                        ? new SecureRandom().generateSeed(32)
                        : configured.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) throw new IllegalArgumentException("模拟渠道密钥至少需要 32 字节");
        key = new SecretKeySpec(bytes, "HmacSHA256");
    }

    private byte[] mac(byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String sign(byte[] body) {
        return HexFormat.of().formatHex(mac(body));
    }

    public boolean verifies(byte[] body, String signature) {
        if (signature == null || !signature.matches("[0-9a-f]{64}")) return false;
        return MessageDigest.isEqual(mac(body), HexFormat.of().parseHex(signature));
    }
}
