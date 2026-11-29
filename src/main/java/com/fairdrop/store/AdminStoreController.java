package com.fairdrop.store;

import com.fairdrop.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端的门店接口。路由在 /api/admin 下，LoginRequiredInterceptor 统一要求 ADMIN，这里不用再判断权限。
 *
 * <p>Controller 只做两件事：把 HTTP 请求变成参数（顺带用 Bean Validation 校验），把返回值变成 HTTP 响应。
 * 规则和 SQL 不写在这里。
 */
@RestController
@RequestMapping("/api/admin/stores")
public class AdminStoreController {

    private final StoreService storeService;

    public AdminStoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    /** 分页列表，含停用的门店；name 按名字模糊查。 */
    @GetMapping
    public PageResult<StoreView> list(
            @RequestParam(required = false) @Size(max = 64, message = "名字最多 64 个字") String name,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "每页 1 到 100 条")
            @Max(value = 100, message = "每页 1 到 100 条") int size) {
        return storeService.page(name, page, size);
    }

    @GetMapping("/{storeId}")
    public StoreView get(@PathVariable long storeId) {
        return storeService.get(storeId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StoreView create(@Valid @RequestBody StoreForm form) {
        return storeService.create(form);
    }

    @PutMapping("/{storeId}")
    public StoreView update(@PathVariable long storeId, @Valid @RequestBody StoreForm form) {
        return storeService.update(storeId, form);
    }

    @PostMapping("/{storeId}/disable")
    public StoreView disable(@PathVariable long storeId) {
        return storeService.disable(storeId);
    }

    @PostMapping("/{storeId}/enable")
    public StoreView enable(@PathVariable long storeId) {
        return storeService.enable(storeId);
    }
}
