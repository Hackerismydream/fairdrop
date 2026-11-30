package com.fairdrop.drop;

import com.fairdrop.common.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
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
 * 管理端发售接口。放在 /api/admin 下，由 LoginRequiredInterceptor 统一要求 ADMIN 角色，
 * 不需要在每个方法上再标注解，新加的管理接口也不会漏掉权限检查。
 *
 * <p>Controller 只做参数和返回：校验交给 Bean Validation，状态怎么变、事务怎么划交给 {@link AdminDropService}。
 */
@RestController
@RequestMapping("/api/admin/drops")
public class AdminDropController {

    private final AdminDropService adminDropService;

    public AdminDropController(AdminDropService adminDropService) {
        this.adminDropService = adminDropService;
    }

    /** 分页列表：所有外壳、所有状态，新建的在前；status 按状态过滤。 */
    @GetMapping
    public PageResult<DropView> list(
            @RequestParam(required = false) DropStatus status,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "每页 1 到 100 条")
            @Max(value = 100, message = "每页 1 到 100 条") int size) {
        return adminDropService.page(status, page, size);
    }

    @GetMapping("/{dropId}")
    public DropView detail(@PathVariable long dropId) {
        return adminDropService.detail(dropId);
    }

    /** 新建草稿（发售和款式一起）。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DropView createDraft(@Valid @RequestBody DropForm form) {
        return adminDropService.createDraft(form);
    }

    /** 修改草稿，整体覆盖。已发布的不能改。 */
    @PutMapping("/{dropId}")
    public DropView updateDraft(@PathVariable long dropId, @Valid @RequestBody DropForm form) {
        return adminDropService.updateDraft(dropId, form);
    }

    @PostMapping("/{dropId}/publish")
    public DropView publish(@PathVariable long dropId) {
        return adminDropService.publish(dropId);
    }

    public record CancelForm(@Size(max = 200)
                             @Pattern(regexp = "[^\\r\\n]*") String reason) {}

    @PostMapping("/{dropId}/cancel")
    public DropView cancel(@PathVariable long dropId, @Valid @RequestBody(required = false) CancelForm form) {
        return adminDropService.cancel(dropId, form == null ? null : form.reason());
    }
}
