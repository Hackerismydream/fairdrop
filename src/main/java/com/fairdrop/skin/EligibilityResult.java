package com.fairdrop.skin;

/**
 * 资格判断结果。不通过时 reasonCode 给程序判断，message 给用户看。
 */
public record EligibilityResult(boolean eligible, String reasonCode, String message) {

    public static EligibilityResult ok() {
        return new EligibilityResult(true, null, null);
    }

    public static EligibilityResult deny(String reasonCode, String message) {
        return new EligibilityResult(false, reasonCode, message);
    }
}
