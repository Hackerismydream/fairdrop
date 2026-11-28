package com.fairdrop.drop;

import java.time.LocalDateTime;
import java.util.List;

/** 发售详情。phase 是按服务端时间现算的登记阶段。 */
public record DropView(Long id, String title, String skin, DropStatus status, DropPhase phase,
                       LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime drawAt,
                       Integer paymentWindowMinutes, List<SkuView> skus) {

    public record SkuView(Long id, String name, Integer totalQuota) {
    }

    static DropView of(Drop drop, List<DropSku> skus, LocalDateTime now) {
        return new DropView(drop.getId(), drop.getTitle(), drop.getSkin(), drop.getStatus(), drop.phaseAt(now),
                drop.getOpensAt(), drop.getClosesAt(), drop.getDrawAt(), drop.getPaymentWindowMinutes(),
                skus.stream().map(s -> new SkuView(s.getId(), s.getName(), s.getTotalQuota())).toList());
    }
}
