package com.fairdrop.drop;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/** 发布事务中所有钩子共享的只读视图。 */
public record PublishingDrop(long id, String skin, LocalDateTime opensAt, LocalDateTime closesAt,
                             LocalDateTime drawAt, int paymentWindowMinutes, List<Sku> skus) {
    public record Sku(long id, String name, int totalQuota, int priceCents) {}

    public PublishingDrop {
        skus = List.copyOf(skus);
    }

    public static PublishingDrop of(Drop drop, List<DropSku> skus) {
        var sorted = skus.stream().sorted(Comparator.comparing(DropSku::getId))
                .map(s -> new Sku(s.getId(), s.getName(), s.getTotalQuota(), s.getPriceCents())).toList();
        return new PublishingDrop(drop.getId(), drop.getSkin(), drop.getOpensAt(), drop.getClosesAt(),
                drop.getDrawAt(), drop.getPaymentWindowMinutes(), sorted);
    }
}
