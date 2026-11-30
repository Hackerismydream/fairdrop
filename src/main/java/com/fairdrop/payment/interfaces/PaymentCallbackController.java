package com.fairdrop.payment.interfaces;

import com.fairdrop.auth.PublicApi;
import com.fairdrop.common.BizException;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.Payment;
import com.fairdrop.payment.domain.PaymentChannel;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
public class PaymentCallbackController {
    private final CallbackVerifier verifier;
    private final ObjectMapper json;
    private final PaymentService payment;

    PaymentCallbackController(
            CallbackVerifier verifier, ObjectMapper json, PaymentService payment) {
        this.verifier = verifier;
        this.json = json;
        this.payment = payment;
    }

    @PublicApi
    @PostMapping("/api/payments/callbacks/mock")
    public Map<String, String> callback(
            @RequestBody byte[] body,
            @RequestHeader(value = "X-Mock-Signature", required = false) String signature) {
        if (!verifier.verifies(body, signature))
            throw new BizException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "签名无效");
        PaymentChannel.Receipt receipt;
        try {
            var node = json.readTree(body);
            if (!node.path("amountCents").isIntegralNumber()
                    || !node.path("amountCents").canConvertToInt()
                    || node.path("amountCents").intValue() < 0
                    || !node.path("paidAt").isTextual()
                    || !node.path("channelTxnId").isTextual()
                    || node.path("channelTxnId").asText().isBlank()
                    || node.path("channelTxnId").asText().length() > 64
                    || !node.path("paymentNo").isTextual()
                    || node.path("paymentNo").asText().isBlank())
                throw new IllegalArgumentException();
            receipt = json.treeToValue(node, PaymentChannel.Receipt.class);
            if (receipt.paidAt()==null) throw new IllegalArgumentException();
        } catch (Exception e) {
            throw BizException.badRequest("INVALID_REQUEST", "回调格式无效");
        }
        payment.onSucceeded(receipt, Payment.NoticeSource.HTTP);
        return Map.of("result", "SUCCESS");
    }
}
