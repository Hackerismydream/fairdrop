package com.fairdrop.user;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 18 位居民身份证号的格式和校验位检查（GB 11643-1999）。只能挡住手误，挡不住编造：
 * 真实系统要把姓名和证件号一起送第三方实名核验，这一批没有接。
 */
public final class ChineseIdNumber {

    private static final Pattern FORMAT = Pattern.compile("^\\d{17}[\\dX]$");
    private static final int[] WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
    private static final char[] CHECK_CHARS = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    private ChineseIdNumber() {
    }

    /** 规范化（去空白、x 转大写）并校验；不合法返回 empty。 */
    public static Optional<String> normalize(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String s = raw.strip().toUpperCase(Locale.ROOT);
        if (!FORMAT.matcher(s).matches() || s.charAt(17) != checkChar(s)) {
            return Optional.empty();
        }
        return Optional.of(s);
    }

    /** 按前 17 位算校验位。 */
    public static char checkChar(String first17) {
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (first17.charAt(i) - '0') * WEIGHTS[i];
        }
        return CHECK_CHARS[sum % 11];
    }
}
