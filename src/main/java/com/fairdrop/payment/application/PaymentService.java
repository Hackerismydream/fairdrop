package com.fairdrop.payment.application;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.payment.domain.*;

import org.slf4j.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;

@Service
public class PaymentService {
    private final PaymentRepository payments;
    private final OrderRepository orders;
    private final PaymentChannel channel;
    private final DropQueryService drops;
    private final TransactionTemplate tx;

    public PaymentService(
            PaymentRepository payments,
            OrderRepository orders,
            PaymentChannel channel,
            DropQueryService drops,
            TransactionTemplate tx) {
        this.payments = payments;
        this.orders = orders;
        this.channel = channel;
        this.drops = drops;
        this.tx = tx;
    }

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    public record Created(String paymentNo, int amountCents, LocalDateTime expireAt) {}

    public Created create(long userId, String orderNo) {
        var made =
                tx.execute(
                        status -> {
                            String no = OrderNumbers.generate("PY", 16);
                            if (payments.create(no, orderNo, userId) == 0) {
                                orders.byNo(orderNo, true)
                                        .filter(o -> o.userId() == userId)
                                        .orElseThrow(OrderLookup::missing);
                                throw BizException.conflict("ORDER_NOT_PAYABLE", "订单已到期或不能付款");
                            }
                            var order = orders.byNo(orderNo, true).orElseThrow();
                            drops.requireInActiveSkin(order.dropId());
                            return new ChannelOrder(no, order);
                        });
        var order = made.order();
        channel.create(
                made.no(),
                order.dropId(),
                userId,
                order.amountCents(),
                order.expireAt().toInstant(OrderSummary.OFFSET));
        return new Created(made.no(), order.amountCents(), order.expireAt());
    }

    private record ChannelOrder(String no, Order order) {}

    @Transactional
    public void onSucceeded(PaymentChannel.Receipt receipt, Payment.NoticeSource source) {
        boolean changed;
        try {
            changed =
                    payments.succeed(
                            receipt.paymentNo(),
                            receipt.channelTxnId(),
                            receipt.amountCents(),
                            LocalDateTime.ofInstant(receipt.paidAt(), OrderSummary.OFFSET),
                            source);
        } catch (DuplicateKeyException conflict) {
            // 同一渠道流水号不可能属于两个支付单；保留原账并交人工核对。
            log.error("支付流水号已绑定其他支付单 payment={}", receipt.paymentNo());
            throw BizException.conflict("CHANNEL_TXN_CONFLICT", "流水号与支付单不一致");
        }
        var payment =
                payments.payment(receipt.paymentNo())
                        .orElseThrow(() -> BizException.notFound("PAYMENT_NOT_FOUND", "支付不存在"));
        if (payment.amountCents() != receipt.amountCents()) {
            log.error("回调金额与支付单不一致 payment={}", payment.paymentNo());
            throw BizException.badRequest("AMOUNT_MISMATCH", "金额不符");
        }
        if (!changed) {
            if (!Objects.equals(payment.channelTxnId(), receipt.channelTxnId()))
                log.error("成功支付的流水号发生变化 payment={}", payment.paymentNo());
            return;
        }
        if (!orders.credit(payment.orderId(), payment.id())) {
            var latest = orders.byId(payment.orderId());
            payments.requestRefund(payment, RefundRule.forUncredited(latest.status()));
        }
    }
}
