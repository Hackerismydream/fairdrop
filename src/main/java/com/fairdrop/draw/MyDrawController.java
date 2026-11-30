package com.fairdrop.draw;

import com.fairdrop.auth.UserContext;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MyDrawController {
    private final MyDrawQuery query;

    MyDrawController(MyDrawQuery query) {
        this.query = query;
    }

    @GetMapping("/api/drops/{id}/draw/me")
    MyDrawQuery.MyDraw find(@PathVariable long id) {
        return query.find(UserContext.require().id(), id);
    }
}
