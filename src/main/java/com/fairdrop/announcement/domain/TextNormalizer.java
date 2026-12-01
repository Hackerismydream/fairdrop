package com.fairdrop.announcement.domain;

import java.text.Normalizer;
import java.util.Locale;

public final class TextNormalizer {
    private static final String IGNORED = "·•-_—~|()[]【】「」『』\"'“”‘’:,.。!?";

    private TextNormalizer() {}

    public static String normalize(String text) {
        StringBuilder result = new StringBuilder();
        Normalizer.normalize(text, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .codePoints()
                .filter(
                        c ->
                                !Character.isWhitespace(c)
                                        && !Character.isSpaceChar(c)
                                        && IGNORED.indexOf(c) < 0)
                .forEach(result::appendCodePoint);
        return result.toString();
    }
}
