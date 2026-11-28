package com.fairdrop.drop;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端发售接口。放在 /api/admin 下，由 LoginRequiredInterceptor 统一要求 ADMIN 角色，
 * 不需要在每个方法上再标注解，新加的管理接口也不会漏掉权限检查。
 */
@RestController
@RequestMapping("/api/admin/drops")
public class AdminDropController {

    private final DropQueryService dropQueryService;

    public AdminDropController(DropQueryService dropQueryService) {
        this.dropQueryService = dropQueryService;
    }

    /** 所有发售，含草稿和其他外壳的。 */
    @GetMapping
    public List<DropView> listAll() {
        return dropQueryService.listAll();
    }
}
