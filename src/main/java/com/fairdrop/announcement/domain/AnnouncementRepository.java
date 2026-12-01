package com.fairdrop.announcement.domain;

import java.time.LocalDateTime;
import java.util.List;

public interface AnnouncementRepository {
    List<Announcement> versions(long dropId);

    Announcement version(long dropId, int version);

    Announcement latest(long dropId);

    Announcement published(long dropId);

    void insert(Announcement row);

    boolean publish(Announcement row, LocalDateTime at, String anchor, String override);

    AnnouncementCheck check(long checkId);

    AnnouncementCheck lastCheck(long announcementId, boolean doneOnly);

    List<AnnouncementCheck> checks(long announcementId);

    void abortStale(long announcementId, LocalDateTime before, LocalDateTime at);

    void insert(AnnouncementCheck row);

    boolean finish(AnnouncementCheck row);

    AnnouncementOverride override(long checkId);

    void insert(AnnouncementOverride row);

    boolean approve(AnnouncementOverride row, long admin, LocalDateTime at);
}
