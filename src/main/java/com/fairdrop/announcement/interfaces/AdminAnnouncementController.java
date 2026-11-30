package com.fairdrop.announcement.interfaces;

import static com.fairdrop.announcement.interfaces.AnnouncementViews.*;

import com.fairdrop.announcement.application.*;
import com.fairdrop.auth.UserContext;
import com.fairdrop.common.BizException;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/drops/{dropId}")
class AdminAnnouncementController {
    private final AnnouncementService service;
    private final AnnouncementQueryService query;
    private final AnnouncementCheckService checks;
    private final OverrideService overrides;
    private final PublishGateService gate;

    AdminAnnouncementController(
            AnnouncementService service,
            AnnouncementQueryService query,
            AnnouncementCheckService checks,
            OverrideService overrides,
            PublishGateService gate) {
        this.service = service;
        this.query = query;
        this.checks = checks;
        this.overrides = overrides;
        this.gate = gate;
    }

    record Draft(
            @NotBlank @Pattern(regexp = "[^\\r\\n\\u0085\\u2028\\u2029]{1,128}") String title,
            @NotBlank @Pattern(regexp = "(?s).{1,10000}") String body) {}

    record Reason(@NotBlank @Pattern(regexp = "(?s).{10,500}") String reason) {}

    @GetMapping("/announcements")
    List<AnnouncementView> versions(@PathVariable long dropId) {
        return query.versions(dropId).stream().map(AnnouncementView::of).toList();
    }

    @PostMapping("/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    AnnouncementView create(@PathVariable long dropId, @Valid @RequestBody Draft draft) {
        return AnnouncementView.of(
                new AnnouncementQueryService.Version(
                        service.create(
                                dropId, draft.title(), draft.body(), UserContext.require().id()),
                        null));
    }

    @GetMapping("/announcements/{version}")
    AnnouncementView version(@PathVariable long dropId, @PathVariable int version) {
        return AnnouncementView.of(query.version(dropId, version));
    }

    @PostMapping("/announcements/{version}/checks")
    CheckView check(@PathVariable long dropId, @PathVariable int version) {
        return CheckView.of(
                query.checked(checks.check(dropId, version, UserContext.require().id()), version));
    }

    @GetMapping("/announcements/{version}/checks")
    List<CheckView> checks(@PathVariable long dropId, @PathVariable int version) {
        return query.checks(dropId, version).stream().map(CheckView::of).toList();
    }

    @PostMapping("/announcements/{version}/checks/{checkId}/override")
    @ResponseStatus(HttpStatus.CREATED)
    OverrideView request(
            @PathVariable long dropId,
            @PathVariable int version,
            @PathVariable long checkId,
            @Valid @RequestBody Reason request) {
        if (request.reason().strip().codePointCount(0, request.reason().strip().length()) < 10)
            throw BizException.badRequest("INVALID_REQUEST", "请填写至少十个字的原因");
        return OverrideView.of(
                overrides.request(
                        dropId, version, checkId, request.reason(), UserContext.require().id()));
    }

    @PostMapping("/announcements/{version}/checks/{checkId}/override/approve")
    OverrideView approve(
            @PathVariable long dropId, @PathVariable int version, @PathVariable long checkId) {
        return OverrideView.of(
                overrides.approve(dropId, version, checkId, UserContext.require().id()));
    }

    @GetMapping("/publish-gate")
    PublishGateService.Gate gate(@PathVariable long dropId) {
        return gate.gate(dropId);
    }
}
