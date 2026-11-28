package com.fairdrop.registration.readiness;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理端：开抽前检查。路由在 /api/admin 下，LoginRequiredInterceptor 统一要求 ADMIN。 */
@RestController
@RequestMapping("/api/admin/drops")
public class DrawReadinessController {

    private final DrawReadinessService readinessService;

    public DrawReadinessController(DrawReadinessService readinessService) {
        this.readinessService = readinessService;
    }

    @GetMapping("/{dropId}/draw-readiness")
    public DrawReadinessService.DrawReadinessView check(@PathVariable long dropId) {
        return readinessService.check(dropId);
    }
}
