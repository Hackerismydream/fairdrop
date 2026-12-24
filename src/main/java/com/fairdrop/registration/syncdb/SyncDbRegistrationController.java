package com.fairdrop.registration.syncdb;

import com.fairdrop.auth.UserContext;
import com.fairdrop.registration.AckModeConditions;
import com.fairdrop.registration.Registration;
import com.fairdrop.registration.RegistrationStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.LocalDateTime;
import org.springframework.context.annotation.Conditional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登记接口（ack-mode=SYNC_DB），都要登录（没有 @PublicApi）。
 *
 * <ul>
 *   <li>200 REGISTERED：登记成功，这一行已经写进库；200 ALREADY_REGISTERED：已经登记过，款式和受理时间是库里的；</li>
 *   <li>409：不在登记期内（REGISTRATION_NOT_OPEN、REGISTRATION_CLOSED），或者登记过、这次换了款式
 *       （REGISTRATION_SKU_LOCKED）；</li>
 *   <li>403：不满足当前外壳的资格规则；400：款式不属于这场发售。</li>
 * </ul>
 * 请求线程做完全部工作才返回，返回时库里已经有这一行，所以没有 202「处理中」。
 *
 * <p>路由和 {@link com.fairdrop.registration.RegistrationController} 一样，按 ack-mode 只注册其中一个，
 * 见 {@link AckModeConditions}。
 */
@RestController
@RequestMapping("/api/drops/{dropId}/registrations")
@Conditional(AckModeConditions.SyncDb.class)
public class SyncDbRegistrationController {

    private final SyncDbRegistrationService registrationService;

    public SyncDbRegistrationController(SyncDbRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    /** 登记一场发售。 */
    @PostMapping
    public RegistrationResponse register(@PathVariable long dropId, @Valid @RequestBody RegisterRequest request) {
        long userId = UserContext.require().id();
        SyncDbRegistrationService.Result result = registrationService.register(userId, dropId, request.skuId());
        String message = result.status() == RegistrationStatus.REGISTERED ? "登记成功" : "你已经登记过这场发售";
        Registration row = result.row();
        return new RegistrationResponse(result.status(), message, dropId, row.getSkuId(), row.getAcceptedAt());
    }

    /** 我在这场发售里的登记状态，以数据库为准。 */
    @GetMapping("/me")
    public SyncDbRegistrationService.MyRegistration me(@PathVariable long dropId) {
        return registrationService.findMine(UserContext.require().id(), dropId);
    }

    public record RegisterRequest(@NotNull(message = "请选择款式") @Positive(message = "款式不合法") Long skuId) {
    }

    /** 登记接口的响应体，字段和另外两种确认模式的一样。 */
    public record RegistrationResponse(RegistrationStatus status, String message, long dropId, long skuId,
                                       LocalDateTime acceptedAt) {
    }
}
