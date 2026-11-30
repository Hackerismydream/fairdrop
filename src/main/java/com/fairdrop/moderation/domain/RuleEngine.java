package com.fairdrop.moderation.domain;

import java.util.*;

public class RuleEngine {
    public record Result(
            String verdict,
            Set<String> hits,
            Set<ContactExtractor.Contact> contacts,
            boolean keyword) {
        public List<String> phones() {
            if (hits.contains("MANY_CONTACTS")) return List.of();
            return contacts.stream()
                    .filter(c -> c.type().equals("PHONE"))
                    .map(ContactExtractor.Contact::value)
                    .toList();
        }
    }

    private final RuleSet rules;
    private final ContactExtractor extractor;

    public RuleEngine(RuleSet rules) {
        this.rules = rules;
        this.extractor = new ContactExtractor(rules);
    }

    public Result evaluate(String content) {
        String text = TextNormalizer.normalize(content, rules);
        var contacts = extractor.extract(text);
        var hits = new LinkedHashSet<String>();
        contacts.forEach(c -> hits.add("CONTACT_" + c.type()));
        if (contacts.stream().filter(c -> c.type().equals("PHONE")).count()
                > rules.maxPhonesPerPost()) hits.add("MANY_CONTACTS");
        if (extractor.externalLink(text)) hits.add("LINK");
        if (rules.markers().get("diversion").stream().anyMatch(text::contains))
            hits.add("DIVERSION");
        boolean destination = !hits.isEmpty();
        if (rules.intent().stream().anyMatch(text::contains)) hits.add("INTENT");
        if (rules.grey().stream().filter(text::contains).count() >= 2) hits.add("GREY");
        boolean block =
                hits.contains("INTENT")
                        && destination
                        && rules.reportMarkers().stream().noneMatch(text::contains);
        return new Result(
                block ? "BLOCK" : hits.isEmpty() ? "PASS" : "SUSPECT",
                hits,
                contacts,
                rules.keywords().stream().anyMatch(text::contains));
    }
}
