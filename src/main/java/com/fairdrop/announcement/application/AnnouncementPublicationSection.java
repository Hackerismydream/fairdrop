package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.AnnouncementRepository;
import com.fairdrop.draw.PublicationSection;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
class AnnouncementPublicationSection implements PublicationSection {
    private final AnnouncementRepository repo;

    AnnouncementPublicationSection(AnnouncementRepository repo) {
        this.repo = repo;
    }

    public String name() {
        return "announcement";
    }

    public Optional<?> content(long dropId) {
        var row = repo.published(dropId);
        if (row == null) return Optional.empty();
        var section = new LinkedHashMap<String, String>();
        section.put("anchor", row.anchorJson);
        section.put("title", row.title);
        section.put("body", row.body);
        if (row.overrideRecordJson != null) section.put("overrideRecord", row.overrideRecordJson);
        return Optional.of(section);
    }
}
