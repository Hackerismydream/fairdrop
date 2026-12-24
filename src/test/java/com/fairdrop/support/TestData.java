package com.fairdrop.support;

import com.fairdrop.user.ChineseIdNumber;
import java.util.concurrent.ThreadLocalRandom;

public final class TestData {

    private TestData() {
    }

    /** 199 开头的随机手机号。每次随机，重复跑 mvn test 不会撞上 60 秒发码冷却。 */
    public static String randomPhone() {
        return "199" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }

    /** 校验位正确的随机身份证号（地区码固定，出生日期和顺序码随机）。纯测试数据。 */
    public static String randomIdNumber() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        String first17 = "110105"
                + (1970 + r.nextInt(30))
                + String.format("%02d", 1 + r.nextInt(12))
                + String.format("%02d", 1 + r.nextInt(28))
                + String.format("%03d", r.nextInt(1000));
        return first17 + ChineseIdNumber.checkChar(first17);
    }
}
