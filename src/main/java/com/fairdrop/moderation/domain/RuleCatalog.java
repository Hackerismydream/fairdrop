package com.fairdrop.moderation.domain;

public interface RuleCatalog {
    RuleEngine get(String version);

    String currentVersion();
}
