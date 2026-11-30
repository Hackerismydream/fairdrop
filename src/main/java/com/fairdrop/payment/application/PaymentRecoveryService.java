package com.fairdrop.payment.application;

import com.fairdrop.payment.domain.*;

import org.slf4j.*;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class PaymentRecoveryService {
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final OrderClosingService closing;
    private final PaymentChannel channel;
    private final PaymentService service;
    private final PaymentProperties settings;

    public PaymentRecoveryService(
            OrderRepository orders,
            PaymentRepository payments,
            OrderClosingService closing,
            PaymentChannel channel,
            PaymentService service,
            PaymentProperties settings) {
        this.orders = orders;
        this.payments = payments;
        this.closing = closing;
        this.channel = channel;
        this.service = service;
        this.settings = settings;
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentRecoveryService.class);

    public void closeOnce() {
        for (long id : orders.expired(settings.closeBatch())) {
            try {
                closing.closeOne(id);
            } catch (RuntimeException e) {
                log.warn("关单失败 id={}", id, e);
            }
        }
    }

    public void queryOnce() {
        for (String no : payments.dueQueries(settings.queryBatch())) {
            try {
                var success = channel.query(no);
                if (success instanceof PaymentChannel.Receipt receipt)
                    service.onSucceeded(receipt, Payment.NoticeSource.QUERY);
                else payments.deferQuery(no);
            } catch (RuntimeException e) {
                log.warn("主动查询失败 payment={}", no, e);
                payments.deferQuery(no);
            }
        }
    }

    public void refundOnce() {
        for (var refund : payments.refundsDue()) {
            try {
                if (channel.refund(refund)) {
                    payments.refundSucceeded(refund.id());
                    continue;
                }
            } catch (RuntimeException e) {
                log.warn("渠道退款调用异常 id={}", refund.id(), e);
            }
            payments.retryRefund(refund.id());
            if (refund.attempts() >= 10) log.error("退款连续失败 id={}", refund.id());
            else log.warn("退款需要重试 id={}", refund.id());
        }
    }
}
