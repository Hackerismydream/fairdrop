package com.fairdrop.fcfs.application;

import com.fairdrop.fcfs.domain.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Compensations {
    enum Decision {
        PROCEED,
        REFUNDED,
        ALREADY_REFUNDED,
        UNKNOWN
    }

    private final Ledger ledger;
    private final SaleRepository sales;
    private final StockStore stock;
    private final long grace;

    Compensations(Ledger ledger, SaleRepository sales, StockStore stock, FcfsProperties props) {
        this.ledger = ledger;
        this.sales = sales;
        this.stock = stock;
        this.grace = props.reserveGrace().toMillis();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean prepare(Reservation r) {
        if (!sales.lockActive(r.saleId(), SaleRepository.LockMode.EXCLUSIVE)
                || ledger.purchased(r.orderNo())
                || ledger.rejection(r.orderNo()) != null) return false;
        ledger.prepareCompensation(r);
        return true;
    }

    // 冷路径取排他锁，和消费者从裁决到建单提交持有的场次共享锁互斥。
    @Transactional
    public Decision resolve(Reservation r) {
        sales.lockActive(r.saleId(), SaleRepository.LockMode.EXCLUSIVE);
        String status = ledger.compensationStatus(r.orderNo());
        if (status == null) return Decision.PROCEED;
        if (ledger.purchased(r.orderNo())) {
            ledger.forgetCompensation(r.orderNo());
            return Decision.PROCEED;
        }
        if (status.equals("DONE")) {
            String replay = stock.transition(r, "restore_compensation", 0);
            if (replay.equals("CONFLICT")) recordUnknown(r);
            return Decision.ALREADY_REFUNDED;
        }
        String result = stock.transition(r, "compensate", grace);
        if (result.equals("DONE") || result.equals("REPLAY")) {
            ledger.completeCompensation(r.orderNo());
            return Decision.REFUNDED;
        }
        if (result.equals("C") || result.equals("P") || result.equals("YOUNG")) {
            ledger.forgetCompensation(r.orderNo());
            return Decision.PROCEED;
        }
        recordUnknown(r);
        return Decision.UNKNOWN;
    }

    private void recordUnknown(Reservation r) {
        ledger.audit(r.saleId(), r.skuId(), "MANUAL", "COMPENSATION_UNKNOWN", r.orderNo(), 1, 0);
    }
}
