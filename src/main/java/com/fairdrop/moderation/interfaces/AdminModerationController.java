package com.fairdrop.moderation.interfaces;

import com.fairdrop.auth.UserContext;
import com.fairdrop.common.BizException;
import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/admin/moderation")
public class AdminModerationController {
    private final ModerationQueryService query;
    private final JudgeService judge;

    public AdminModerationController(ModerationQueryService query, JudgeService judge) {
        this.query = query;
        this.judge = judge;
    }

    @GetMapping("/posts")
    public Object posts(
            @RequestParam(required = false) PostStatus status,
            @RequestParam(required = false) @Positive Long dropId,
            @RequestParam(required = false) @Pattern(regexp = "RULE|MODEL|KEYWORD")
                    String autoStage,
            @RequestParam(required = false) @Pattern(regexp = "RULE|MODEL|KEYWORD|HUMAN")
                    String decidedBy,
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to,
            @RequestParam(defaultValue = "1") @Positive int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        if (from != null && to != null && !from.isBefore(to))
            throw BizException.badRequest("INVALID_REQUEST", "时间范围无效");
        return query.page(
                new PostRepository.Filter(
                        dropId,
                        null,
                        null,
                        null,
                        status == null ? null : List.of(status.name()),
                        autoStage,
                        decidedBy,
                        ModerationQueryService.local(from),
                        ModerationQueryService.local(to)),
                page,
                size);
    }

    @GetMapping("/reviews")
    public Object reviews(
            @RequestParam(defaultValue = "OPEN") ReviewStatus status,
            @RequestParam(defaultValue = "1") @Positive int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return query.reviews(status, page, size);
    }

    record Decision(
            @NotNull @Pattern(regexp = "NORMAL|SCALPER") String decision,
            List<@NotNull String> labels,
            @NotNull PostStatus expectedStatus) {}

    @PostMapping("/posts/{id}/judge")
    public Object judge(@PathVariable long id, @Valid @RequestBody Decision b) {
        return query.view(
                judge.judge(
                        id,
                        b.decision(),
                        b.expectedStatus(),
                        b.labels() == null ? List.of() : b.labels(),
                        UserContext.require().id()));
    }

    @PostMapping("/posts/{id}/redispatch")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void redispatch(@PathVariable long id) {
        query.redispatch(id);
    }

    @GetMapping("/stats")
    public Object stats(
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to) {
        return query.stats(query.range(from, to));
    }

    @GetMapping(value = "/export", produces = "application/x-ndjson")
    public ResponseEntity<String> export(
            @RequestParam(required = false) OffsetDateTime from,
            @RequestParam(required = false) OffsetDateTime to) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(query.export(query.range(from, to)));
    }
}
