package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.PostEvalService;
import com.fairdrop.moderation.domain.PostJudge;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("bench")
public class BenchPostEvalController {
    private final PostEvalService service;

    public BenchPostEvalController(PostEvalService service) {
        this.service = service;
    }

    public record Input(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,48}") String runId,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,48}") String itemId,
            @Min(1) int attempt,
            @NotNull @Pattern(regexp = "POST|COMMENT") String kind,
            @NotBlank String content) {}

    @PostMapping("/api/admin/bench/ai/post-eval")
    public PostEvalService.Evaluation evaluate(@Valid @RequestBody Input input) {
        return service.evaluate(
                new PostJudge.Request(
                        input.itemId(),
                        input.attempt(),
                        input.kind(),
                        input.content(),
                        input.runId()));
    }
}
