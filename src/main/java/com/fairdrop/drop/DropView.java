package com.fairdrop.drop;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 发售详情。phase 是按服务端时间现算的登记阶段。 */
public record DropView(Long id, String title, String skin, DropStatus status, DropPhase phase,
                       LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime drawAt,
                       Integer paymentWindowMinutes, List<SkuView> skus) {

    public record SkuView(Long id, String name, Integer totalQuota, int priceCents) {
    }

    static DropView of(Drop drop, List<DropSku> skus, LocalDateTime now) {
        return new DropView(drop.getId(), drop.getTitle(), drop.getSkin(), drop.getStatus(), drop.phaseAt(now),
                drop.getOpensAt(), drop.getClosesAt(), drop.getDrawAt(), drop.getPaymentWindowMinutes(),
                skus.stream().map(s -> new SkuView(s.getId(), s.getName(), s.getTotalQuota(), s.getPriceCents())).toList());
    }

    /** 一批发售和它们的全部款式（一次查出来的）拼成列表，顺序跟 drops 一样。 */
    static List<DropView> listOf(List<Drop> drops, List<DropSku> skus, LocalDateTime now) {
        Map<Long, List<DropSku>> skusByDrop = skus.stream().collect(Collectors.groupingBy(DropSku::getDropId));
        return drops.stream()
                .map(d -> of(d, skusByDrop.getOrDefault(d.getId(), List.of()), now))
                .toList();
    }
}
