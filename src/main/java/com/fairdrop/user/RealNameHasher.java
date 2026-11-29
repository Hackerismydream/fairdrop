package com.fairdrop.user;

import com.fairdrop.config.FairdropProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * 把证件号变成可以落库的哈希：HMAC-SHA256(服务端密钥, 规范化证件号)。
 *
 * <p>为什么不用普通 SHA-256：身份证号的取值空间很小（地区码 × 出生日期 × 顺序码），
 * 库被拖走后，不带密钥的哈希可以被逐个枚举还原。HMAC 的密钥只在服务端配置里，不进数据库。
 *
 * <p>同一个证件号永远得到同一个哈希，所以 fd_user.real_name_hash 上的唯一索引能保证一证一号。
 * 代价是密钥不能随便换：换了之后旧哈希全部对不上，需要另做迁移。
 */
@Component
public class RealNameHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_PEPPER_LENGTH = 32;
    /** 域分隔前缀：以后如果还要哈希别的证件类型，不同类型的同一串数字不会撞在一起。 */
    private static final String DOMAIN = "cn-resident-id:";

    private final SecretKeySpec key;

    public RealNameHasher(FairdropProperties properties) {
        String pepper = properties.realName().pepper();
        if (pepper == null || pepper.length() < MIN_PEPPER_LENGTH) {
            throw new IllegalStateException(
                    "fairdrop.real-name.pepper 未配置或太短（至少 " + MIN_PEPPER_LENGTH + " 个字符）。"
                            + "请设置环境变量 FAIRDROP_REAL_NAME_PEPPER：本机开发用 make run（会带上 .env.example 里的演示值），"
                            + "或者先 export FAIRDROP_REAL_NAME_PEPPER=<至少 32 个字符>；dev 以外的环境用自己的随机字符串");
        }
        this.key = new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    /** @param normalizedIdNumber 已经过 {@link ChineseIdNumber#normalize} 的证件号 */
    public String hash(String normalizedIdNumber) {
        try {
            // Mac 不是线程安全的，每次新建；HMAC 很便宜
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] digest = mac.doFinal((DOMAIN + normalizedIdNumber).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }
}
