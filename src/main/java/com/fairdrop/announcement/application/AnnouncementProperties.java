package com.fairdrop.announcement.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Set;

@ConfigurationProperties("fairdrop.announcement")
public record AnnouncementProperties(
        boolean required, Duration checkStaleAfter, Set<String> requiredFields) {}
