package com.fairdrop.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * fairdrop.* 下的业务配置。外壳选择 fairdrop.skin 由 {@link com.fairdrop.skin.SkinRegistry} 单独读取。
 */
@Validated
@ConfigurationProperties(prefix = "fairdrop")
public record FairdropProperties(
        @NotNull ZoneId zone,
        @Valid @NotNull Auth auth,
        @Valid @NotNull RealName realName,
        Dev dev) {

    /**
     * @param tokenTtl           登录 token 的有效期；每次带 token 访问都会续期
     * @param codeTtl            验证码有效期
     * @param codeResendInterval 同一手机号两次发码的最小间隔
     * @param codeMaxAttempts    一个验证码最多试错几次，超过即作废
     */
    public record Auth(
            @NotNull Duration tokenTtl,
            @NotNull Duration codeTtl,
            @NotNull Duration codeResendInterval,
            @Min(1) int codeMaxAttempts) {
    }

    /** @param pepper 实名信息 HMAC 的密钥，只放在服务端配置或环境变量里 */
    public record RealName(String pepper) {
    }

    /** @param adminPhone dev 种子数据里的管理员手机号 */
    public record Dev(String adminPhone, String secondAdminPhone) {
    }
}
