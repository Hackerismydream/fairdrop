package com.fairdrop.moderation.domain;

import java.util.List;
import java.util.Map;

public record RuleSet(
        String version,
        Map<String, String> seqMap,
        Map<String, String> charMap,
        Map<String, String> digitStrong,
        Map<String, String> digitWeak,
        Map<String, List<String>> markers,
        List<String> intent,
        List<String> grey,
        List<String> keywords,
        List<String> reportMarkers,
        List<String> linkAllowHosts,
        int maxPhonesPerPost) {}
