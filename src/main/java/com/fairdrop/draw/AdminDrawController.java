package com.fairdrop.draw;

import com.fairdrop.auth.UserContext;
import com.fairdrop.common.BizException;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.skin.SkinRegistry;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/drops/{id}/draw")
class AdminDrawController {
    private final DrawPublication publication;
    private final DrawRoster roster;
    private final DropMapper drops;
    private final SkinRegistry skins;

    AdminDrawController(
            DrawPublication publication, DrawRoster roster, DropMapper drops, SkinRegistry skins) {
        this.publication = publication;
        this.roster = roster;
        this.drops = drops;
        this.skins = skins;
    }

    @GetMapping
    DrawPublication.Document status(@PathVariable long id) {
        return publication.document(id);
    }

    @PostMapping
    DrawPublication.Document freeze(@PathVariable long id) {
        roster.freeze(id, false);
        return publication.document(id);
    }

    record Add(
            @Positive long userId,
            @NotNull DrawRoster.Reason reasonCode,
            @Size(max = 255) String note) {}

    @GetMapping("/exclusions")
    List<DrawRoster.Exclusion> exclusions(@PathVariable long id) {
        var drop = drops.selectById(id);
        if (drop == null || !skins.activeSkin().equals(drop.getSkin()))
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        return roster.exclusions(id);
    }

    @PostMapping("/exclusions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void add(@PathVariable long id, @Valid @RequestBody Add form) {
        roster.exclude(
                id,
                new DrawRoster.Exclusion(
                        form.userId, form.reasonCode, form.note, UserContext.require().id()));
    }

    @DeleteMapping("/exclusions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable long id, @RequestParam long userId) {
        if (userId <= 0) throw BizException.badRequest("INVALID_REQUEST", "userId 必须为正整数");
        roster.remove(id, userId);
    }
}
