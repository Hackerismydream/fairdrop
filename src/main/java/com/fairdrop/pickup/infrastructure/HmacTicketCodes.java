package com.fairdrop.pickup.infrastructure;

import com.fairdrop.common.BizException;
import com.fairdrop.pickup.domain.TicketCodes;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Component
class HmacTicketCodes implements TicketCodes {
    private final byte[] derivation;
    private final byte[] index;

    HmacTicketCodes(
            @Value("${FAIRDROP_PICKUP_DERIVATION_KEY:}") String derivation,
            @Value("${FAIRDROP_PICKUP_INDEX_KEY:}") String index) {
        this.derivation = decode(derivation);
        this.index = decode(index);
    }

    private static byte[] decode(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException invalid) {
            return new byte[0];
        }
    }

    private byte[] hmac(byte[] key, String value) {
        if (derivation.length < 32
                || index.length < 32
                || MessageDigest.isEqual(derivation, index)) {
            throw unavailable();
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException invalid) {
            throw unavailable();
        }
    }

    private static BizException unavailable() {
        return BizException.serviceUnavailable("PICKUP_KEYS_UNAVAILABLE", "提货码服务暂不可用");
    }

    public UUID derive(String bookingId, int version) {
        var bytes = ByteBuffer.wrap(hmac(derivation, "pickup:" + bookingId + ":" + version));
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    public String lookup(UUID code) {
        return HexFormat.of().formatHex(hmac(index, code.toString()));
    }
}
