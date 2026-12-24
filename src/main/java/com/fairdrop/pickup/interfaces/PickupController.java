package com.fairdrop.pickup.interfaces;

import com.fairdrop.auth.UserContext;
import com.fairdrop.pickup.application.PickupService;
import com.fairdrop.pickup.domain.Pickups.*;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
class PickupController {
    private final PickupService service;

    PickupController(PickupService service) {
        this.service = service;
    }

    record Store(@Positive long storeId) {}

    record Scan(@NotNull UUID code, @NotNull UUID requestKey) {}

    @GetMapping("/orders/{no}/pickup")
    ResponseEntity<Ticket> current(@PathVariable String no, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return service.current(UserContext.require().id(), no)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/orders/{no}/pickup")
    Ticket issue(
            @PathVariable String no, @Valid @RequestBody Store form, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return service.issue(UserContext.require().id(), no, form.storeId());
    }

    @PostMapping("/pickup/scan")
    ScanResult scan(@Valid @RequestBody Scan form) {
        return service.scan(UserContext.require().id(), form.code(), form.requestKey());
    }

    @PutMapping("/admin/pickup/terminals/{id}")
    void bind(@PathVariable long id, @Valid @RequestBody Store form) {
        service.bind(id, form.storeId());
    }

    @DeleteMapping("/admin/pickup/terminals/{id}")
    void revoke(@PathVariable long id) {
        service.revoke(id);
    }

    @GetMapping("/admin/pickup/receipts")
    List<Receipt> recent() {
        return service.recent();
    }
}
