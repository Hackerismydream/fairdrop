package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.RuleConfig;
import com.fairdrop.draw.DropConfigSnapshot;

public interface ConfigTranslation {
    RuleConfig from(DropConfigSnapshot snapshot);
}
