package com.fairdrop.bench;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("dev & bench")
@RequestMapping("/api/admin/bench/draw-fixtures")
class DrawBenchController {
    private final DrawBenchFixtures fixtures;

    DrawBenchController(DrawBenchFixtures fixtures) {
        this.fixtures = fixtures;
    }

    @PostMapping
    DrawBenchFixtures.Fixture create(@RequestParam int users) {
        return fixtures.create(users);
    }
}
