package com.fairdrop.announcement.infrastructure;

import com.fairdrop.announcement.application.ConfigTranslation;
import com.fairdrop.announcement.domain.RuleConfig;
import com.fairdrop.draw.DropConfigSnapshot;

import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

@Component
class RuleConfigTranslator implements ConfigTranslation {
    public RuleConfig from(DropConfigSnapshot snapshot) {
        return new RuleConfig(
                OffsetDateTime.parse(snapshot.opensAt()),
                OffsetDateTime.parse(snapshot.closesAt()),
                OffsetDateTime.parse(snapshot.drawAt()),
                snapshot.paymentWindowMinutes(),
                snapshot.skus().stream()
                        .map(
                                s ->
                                        new RuleConfig.Sku(
                                                s.name(),
                                                s.quota(),
                                                s.priceCents() == null
                                                        ? null
                                                        : s.priceCents().longValue()))
                        .toList());
    }
}
