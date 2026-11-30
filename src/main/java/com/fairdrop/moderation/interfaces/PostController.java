package com.fairdrop.moderation.interfaces;

import com.fairdrop.auth.*;
import com.fairdrop.moderation.application.PostService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
public class PostController {
    private final PostService service;

    public PostController(PostService service) {
        this.service = service;
    }

    public record Body(
            String content,
            @NotBlank
                    @Pattern(
                            regexp =
                                    "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                    String clientRequestId) {}

    @PostMapping("/api/drops/{id}/posts")
    public ResponseEntity<?> post(@PathVariable long id, @Valid @RequestBody Body body) {
        return create(id, false, body);
    }

    @PostMapping("/api/posts/{id}/comments")
    public ResponseEntity<?> comment(@PathVariable long id, @Valid @RequestBody Body body) {
        return create(id, true, body);
    }

    private ResponseEntity<?> create(long id, boolean comment, Body b) {
        var result =
                service.create(
                        id,
                        comment,
                        UserContext.require().id(),
                        b.content(),
                        UUID.fromString(b.clientRequestId()));
        return ResponseEntity.status(result.fresh() ? 201 : 200).body(service.mine(result.post()));
    }

    @PublicApi
    @GetMapping("/api/drops/{id}/posts")
    public Object feed(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return service.feed(id, false, false, page, size);
    }

    @PublicApi
    @GetMapping("/api/posts/{id}/comments")
    public Object comments(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return service.feed(id, true, false, page, size);
    }

    @GetMapping("/api/me/posts")
    public Object mine(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return service.feed(UserContext.require().id(), false, true, page, size);
    }
}
