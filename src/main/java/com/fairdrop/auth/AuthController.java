package com.fairdrop.auth;

import com.fairdrop.user.MeView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String PHONE_REGEX = "^1[3-9]\\d{9}$";

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 发送登录验证码。同一手机号 60 秒内只能发一次，超过返回 429 和 Retry-After。 */
    @PublicApi
    @PostMapping("/code")
    public SendCodeResponse sendCode(@Valid @RequestBody SendCodeRequest request) {
        AuthService.SendCodeResult result = authService.sendCode(request.phone());
        return new SendCodeResponse(result.cooldownSeconds(), result.expiresInSeconds(), result.devCode(),
                result.devCode() == null ? null : AuthService.DEV_CODE_NOTICE);
    }

    /** 验证码登录；手机号没注册过就自动注册。 */
    @PublicApi
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        AuthService.LoginResult result = authService.login(request.phone(), request.code());
        return new LoginResponse(result.token(), result.expiresInSeconds(), MeView.of(result.user()));
    }

    /** 登出：删掉 Redis 里的 token，之后再用这个 token 访问一律 401。 */
    @PostMapping("/logout")
    public void logout(HttpServletRequest request) {
        BearerToken.from(request).ifPresent(authService::logout);
    }

    public record SendCodeRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = PHONE_REGEX, message = "手机号格式不正确") String phone) {
    }

    /**
     * @param devCode   只有 dev 环境才有，其他环境这个字段不出现
     * @param devNotice devCode 的说明
     */
    public record SendCodeResponse(long cooldownSeconds, long expiresInSeconds, String devCode, String devNotice) {
    }

    public record LoginRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = PHONE_REGEX, message = "手机号格式不正确") String phone,
            @NotBlank(message = "验证码不能为空") @Pattern(regexp = "^\\d{6}$", message = "验证码是 6 位数字") String code) {
    }

    public record LoginResponse(String token, long expiresInSeconds, MeView user) {
    }
}
