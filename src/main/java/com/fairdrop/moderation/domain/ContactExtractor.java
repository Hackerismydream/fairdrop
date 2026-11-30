package com.fairdrop.moderation.domain;

import java.util.*;
import java.util.regex.*;

public final class ContactExtractor {
    public record Contact(String type, String value) {}

    private static final Pattern LINK =
            Pattern.compile(
                    "(?i)(?:https?://|www\\.)?((?:[a-z0-9-]+\\.)+[a-z]{2,})(?:/[^\\s，。]*)?");
    private final RuleSet rules;
    private final Pattern wx, qq;

    public ContactExtractor(RuleSet rules) {
        this.rules = rules;
        wx =
                Pattern.compile(
                        marker("wechat") + "[\\s:号是为]{0,4}([a-z][a-z0-9_-]{5,19})(?![a-z0-9_-])");
        qq = Pattern.compile(marker("qq") + ".{0,6}$");
    }

    private String marker(String type) {
        return "(?:"
                + String.join("|", rules.markers().get(type).stream().map(Pattern::quote).toList())
                + ")";
    }

    public boolean externalLink(String text) {
        var m = LINK.matcher(text);
        while (m.find()) if (!rules.linkAllowHosts().contains(m.group(1))) return true;
        return false;
    }

    public Set<Contact> extract(String text) {
        var found = new LinkedHashSet<Contact>();
        var wechat = wx.matcher(text);
        while (wechat.find()) found.add(new Contact("WECHAT", wechat.group(1)));
        var digits = new StringBuilder();
        var weak = new BitSet();
        int start = 0, separators = 0;
        for (int offset = 0; offset < text.length(); ) {
            int cp = text.codePointAt(offset);
            String c = Character.toString(cp);
            String digit = cp >= '0' && cp <= '9' ? c : rules.digitStrong().get(c);
            boolean isWeak = rules.digitWeak().containsKey(c);
            if (digit != null || isWeak) {
                if (digits.isEmpty()) start = offset;
                weak.set(digits.length(), isWeak);
                digits.append(isWeak ? rules.digitWeak().get(c) : digit);
                separators = 0;
            } else if (!(Character.isWhitespace(cp)
                            || "-_.,·/|~".contains(c)
                            || Character.getType(cp) == Character.OTHER_SYMBOL)
                    || ++separators > 2) {
                finish(found, text, start, digits, weak);
                digits.setLength(0);
                weak.clear();
            }
            offset += Character.charCount(cp);
        }
        finish(found, text, start, digits, weak);
        return found;
    }

    private void finish(
            Set<Contact> found, String text, int start, StringBuilder buffer, BitSet weak) {
        int end = buffer.length();
        if (end - weak.cardinality() < 3) return;
        String digits = buffer.substring(weak.get(0) ? 1 : 0, weak.get(end - 1) ? end - 1 : end);
        String phone = digits.startsWith("86") ? digits.substring(2) : digits;
        if (phone.matches("1[3-9][0-9]{9}")) found.add(new Contact("PHONE", phone));
        if (digits.length() >= 5
                && digits.length() <= 11
                && qq.matcher(text.substring(0, start)).find())
            found.add(new Contact("QQ", digits));
    }
}
