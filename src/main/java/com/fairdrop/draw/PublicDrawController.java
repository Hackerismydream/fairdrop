package com.fairdrop.draw;

import com.fairdrop.auth.PublicApi;
import com.fairdrop.common.BizException;
import com.fairdrop.skin.SkinRegistry;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.stream.Collectors;

@PublicApi
@RestController
class PublicDrawController {
    private final DrawPublication publication;
    private final CommitLog log;
    private final SkinRegistry skins;

    PublicDrawController(DrawPublication publication, CommitLog log, SkinRegistry skins) {
        this.publication = publication;
        this.log = log;
        this.skins = skins;
    }

    @GetMapping("/api/drops/{id}/draw")
    DrawPublication.Document draw(@PathVariable long id) {
        return publication.document(id);
    }

    @GetMapping(value = "/api/drops/{id}/draw/entries.csv", produces = "text/csv;charset=UTF-8")
    String entries(@PathVariable long id) {
        return publication.entries(id);
    }

    @GetMapping(value = "/api/drops/{id}/draw/exclusions.csv", produces = "text/csv;charset=UTF-8")
    String exclusions(@PathVariable long id) {
        return publication.exclusions(id);
    }

    @GetMapping(value = "/api/drops/{id}/draw/results.csv", produces = "text/csv;charset=UTF-8")
    String results(@PathVariable long id) {
        return publication.results(id);
    }

    @GetMapping(value = "/api/draws/log", produces = "application/x-ndjson;charset=UTF-8")
    String log(@RequestParam(defaultValue = "0") long after, @RequestParam(required = false) Long dropId) {
        if (after < 0) throw BizException.badRequest("INVALID_REQUEST", "after 不能小于零");
        if (dropId != null && dropId <= 0) throw BizException.badRequest("INVALID_REQUEST", "dropId 必须大于零");
        return log.after(skins.activeSkin(), after, dropId).stream()
                .map(line -> DropConfigSnapshot.json(line) + "\n")
                .collect(Collectors.joining());
    }
}
