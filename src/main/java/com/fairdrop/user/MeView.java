package com.fairdrop.user;

/** 返回给前端的当前用户信息。手机号打码，实名只给「是否已实名」。 */
public record MeView(Long id, String nickname, UserRole role, String phone, boolean realNameVerified) {

    public static MeView of(User user) {
        return new MeView(user.getId(), user.getNickname(), user.getRole(), mask(user.getPhone()),
                user.realNameVerified());
    }

    static String mask(String phone) {
        if (phone == null || phone.length() != 11) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
