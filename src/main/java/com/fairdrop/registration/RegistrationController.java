package com.fairdrop.registration;

import com.fairdrop.auth.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登记接口，都要登录（没有 @PublicApi）。ack-mode 是 BROKER_CONFIRM 或 REDIS_STREAM 时才注册；
 * SYNC_DB 用同样路由的 {@link com.fairdrop.registration.syncdb.SyncDbRegistrationController}，见 {@link AckModeConditions}。
 */
@RestController
@RequestMapping("/api/drops/{dropId}/registrations")
@Conditional(AckModeConditions.NotSyncDb.class)
public class RegistrationController {

    private final RegistrationService registrationService;

    public RegistrationController(RegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    /**
     * 登记一场发售。
     *
     * <ul>
     *   <li>200 REGISTERED：登记成功；200 ALREADY_REGISTERED：已经登记过；</li>
     *   <li>202 PROCESSING：已受理但没拿到 broker 确认，不算成功，请稍后用 GET /me 查看，必要时重新提交。
     *       库里还没有行、又在重发冷却期内的重复提交也回 202（不重发）。
     *       核对模式（Redis 切过主）下，新登记、库里还没有行的重复提交确认了也回 202，不带 skuId 和 acceptedAt：
     *       最终款式以 GET /me 为准；</li>
     *   <li>409：不在登记窗口内，或者已经登记过、这次换了款式（REGISTRATION_SKU_LOCKED，款式在首次受理时就定了）；</li>
     *   <li>403：不满足当前外壳的资格规则；400：款式不属于这场发售。</li>
     * </ul>
     * 返回 CompletableFuture：请求线程只把发送交给发送线程池，不等发送也不等确认，马上归还给 Tomcat；
     * broker 确认回来（或者超时）时再写响应。
     */
    @PostMapping
    public CompletableFuture<ResponseEntity<RegistrationResponse>> register(@PathVariable long dropId,
                                                                            @Valid @RequestBody RegisterRequest request) {
        // 必须在请求线程上取：确认回调线程上没有 UserContext
        long userId = UserContext.require().id();
        return registrationService.register(userId, dropId, request.skuId())
                .thenApply(RegistrationController::toResponse);
    }

    /** 我在这场发售里的登记状态，以数据库为准。 */
    @GetMapping("/me")
    public RegistrationService.MyRegistration me(@PathVariable long dropId) {
        return registrationService.findMine(UserContext.require().id(), dropId);
    }

    private static ResponseEntity<RegistrationResponse> toResponse(RegistrationService.Outcome outcome) {
        return switch (outcome.status()) {
            case REGISTERED -> ResponseEntity.ok(RegistrationResponse.of(outcome, "登记成功"));
            case ALREADY_REGISTERED -> ResponseEntity.ok(RegistrationResponse.of(outcome, "你已经登记过这场发售"));
            case PROCESSING -> ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(RegistrationResponse.of(outcome, outcome.skuId() == null
                            ? "处理中，最终款式以「我的登记」为准，请稍后查看"
                            : "处理中，请稍后查看"));
            case NOT_REGISTERED -> throw new IllegalStateException("登记接口不会返回 NOT_REGISTERED");
        };
    }

    public record RegisterRequest(@NotNull(message = "请选择款式") @Positive(message = "款式不合法") Long skuId) {
    }

    /** skuId、acceptedAt 为 null 时不输出（核对模式下的 202）。 */
    public record RegistrationResponse(RegistrationStatus status, String message, long dropId, Long skuId,
                                       LocalDateTime acceptedAt) {
        static RegistrationResponse of(RegistrationService.Outcome o, String message) {
            return new RegistrationResponse(o.status(), message, o.dropId(), o.skuId(), o.acceptedAt());
        }
    }
}
