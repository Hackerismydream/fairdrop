package com.fairdrop.moderation.interfaces;

import com.fairdrop.auth.UserContext;
import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.LeadStatus;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/drops/{dropId}/scalper-leads")
public class AdminScalperLeadController {
    private final ScalperLeadService service;
    private final ScalperLeadQuery query;
    private final LeadSyncService sync;

    public AdminScalperLeadController(
            ScalperLeadService service, ScalperLeadQuery query, LeadSyncService sync) {
        this.service = service;
        this.query = query;
        this.sync = sync;
    }

    @GetMapping
    public Object page(
            @PathVariable long dropId, @RequestParam(required = false) LeadStatus status) {
        return query.page(dropId, status);
    }

    @PostMapping("/sync")
    public Object sync(@PathVariable long dropId) {
        sync.refresh(dropId);
        return query.page(dropId, null);
    }

    public record Decision(
            @NotNull @Pattern(regexp = "EXCLUDE|DISMISS") String decision,
            @NotNull LeadStatus expectedStatus,
            @NotNull @PositiveOrZero Long evidenceLinkId,
            @Size(max = 255) String note) {}

    @PostMapping("/{leadId}/decision")
    public Object decide(
            @PathVariable long dropId,
            @PathVariable long leadId,
            @Valid @RequestBody Decision body) {
        service.decide(
                dropId,
                leadId,
                body.expectedStatus(),
                body.decision().equals("EXCLUDE"),
                body.evidenceLinkId(),
                body.note(),
                UserContext.require().id());
        return query.page(dropId, null).items().stream()
                .filter(l -> l.id() == leadId)
                .findFirst()
                .orElseThrow();
    }
}
