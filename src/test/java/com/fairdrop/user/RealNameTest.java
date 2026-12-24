package com.fairdrop.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.config.FairdropProperties;
import java.time.Duration;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class RealNameTest {

    /** GB 11643-1999 标准里的示例号码。 */
    private static final String SAMPLE = "11010519491231002X";

    @Test
    void idNumber_checksumAndNormalization() {
        assertThat(ChineseIdNumber.normalize(SAMPLE)).contains(SAMPLE);
        assertThat(ChineseIdNumber.normalize(" 11010519491231002x ")).contains(SAMPLE);
        assertThat(ChineseIdNumber.normalize("110105194912310021")).isEmpty();
        assertThat(ChineseIdNumber.normalize("11010519491231002")).isEmpty();
        assertThat(ChineseIdNumber.normalize("1101051949123100AX")).isEmpty();
        assertThat(ChineseIdNumber.normalize(null)).isEmpty();
    }

    @Test
    void hash_isDeterministicKeyedAndHidesInput() {
        RealNameHasher a = hasher("pepper-a-0123456789-0123456789-0123");
        RealNameHasher b = hasher("pepper-b-0123456789-0123456789-0123");

        String h = a.hash(SAMPLE);
        assertThat(h).matches("[0-9a-f]{64}").doesNotContain("19491231");
        assertThat(a.hash(SAMPLE)).isEqualTo(h);
        // 换了密钥结果不同：拿到库的人没有密钥就没法枚举还原
        assertThat(b.hash(SAMPLE)).isNotEqualTo(h);
    }

    @Test
    void missingOrShortPepper_failsFast() {
        assertThatThrownBy(() -> hasher(null)).hasMessageContaining("FAIRDROP_REAL_NAME_PEPPER");
        assertThatThrownBy(() -> hasher("too-short")).hasMessageContaining("至少 32");
    }

    private static RealNameHasher hasher(String pepper) {
        return new RealNameHasher(new FairdropProperties(ZoneId.of("Asia/Shanghai"),
                new FairdropProperties.Auth(Duration.ofMinutes(30), Duration.ofMinutes(5), Duration.ofSeconds(60), 5),
                new FairdropProperties.RealName(pepper), null));
    }
}
