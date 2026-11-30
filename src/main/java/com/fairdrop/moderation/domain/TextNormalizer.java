package com.fairdrop.moderation.domain;

import java.text.Normalizer;
import java.util.Locale;

public final class TextNormalizer {
    public static String normalize(String input, RuleSet rules) {
        String result =
                Normalizer.normalize(input, Normalizer.Form.NFKC)
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("[\\u200b-\\u200f\\u2060\\ufeff\\ufe0f\\u20e3]", "");
        for (var entry : rules.seqMap().entrySet())
            result = result.replace(entry.getKey(), entry.getValue());
        StringBuilder output = new StringBuilder();
        result.codePoints()
                .mapToObj(Character::toString)
                .forEach(c -> output.append(rules.charMap().getOrDefault(c, c)));
        return output.toString();
    }
}
