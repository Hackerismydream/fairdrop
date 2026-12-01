package com.fairdrop.announcement.interfaces;

import com.fairdrop.announcement.application.AnnouncementQueryService;
import com.fairdrop.auth.PublicApi;

import org.springframework.web.bind.annotation.*;

@PublicApi
@RestController
class PublicAnnouncementController {
    private final AnnouncementQueryService query;

    PublicAnnouncementController(AnnouncementQueryService query) {
        this.query = query;
    }

    @GetMapping("/api/drops/{dropId}/announcement")
    AnnouncementViews.PublicView announcement(@PathVariable long dropId) {
        return AnnouncementViews.PublicView.of(query.published(dropId));
    }
}
