package com.fairdrop.registration;

import com.fairdrop.auth.UserContext;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 「我的登记」列表，要登录。只看库里的行，三种确认模式都注册（不像登记接口按 ack-mode 二选一）。
 * 处理中、核对中的登记（去重位在、库里还没有行）不在这里，看 GET /api/drops/{id}/registrations/me。
 */
@RestController
@RequestMapping("/api/users/me/registrations")
public class MyRegistrationListController {

    private final MyRegistrationListService service;

    public MyRegistrationListController(MyRegistrationListService service) {
        this.service = service;
    }

    /**
     * 落库时间新的在前。返回 {items, page, size, hasMore}，不返回总数。
     * 只列当前外壳的发售，已取消的也列（dropStatus 是 CANCELLED）。
     */
    @GetMapping
    public MyRegistrationListService.Page list(
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "每页 1 到 50 条")
            @Max(value = 50, message = "每页 1 到 50 条") int size) {
        return service.list(UserContext.require().id(), page, size);
    }
}
