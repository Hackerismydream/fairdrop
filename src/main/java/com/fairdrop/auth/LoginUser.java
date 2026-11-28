package com.fairdrop.auth;

import com.fairdrop.user.UserRole;
import java.util.Map;
import java.util.Optional;

/**
 * 登录态里保存的用户信息，存在 Redis 的 token Hash 里，请求期间放在 {@link UserContext}。
 *
 * <p>角色在登录时写入，之后改角色要重新登录才生效（token 最长 30 分钟不活动就过期）。
 */
public record LoginUser(long id, String nickname, UserRole role) {

    static final String FIELD_ID = "id";
    static final String FIELD_NICKNAME = "nickname";
    static final String FIELD_ROLE = "role";

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }

    Map<String, String> toHash() {
        return Map.of(FIELD_ID, Long.toString(id), FIELD_NICKNAME, nickname, FIELD_ROLE, role.name());
    }

    /** Hash 缺字段或内容不合法时返回 empty，当成无效 token 处理，而不是抛 500。 */
    static Optional<LoginUser> fromHash(Map<Object, Object> hash) {
        try {
            Object id = hash.get(FIELD_ID);
            Object nickname = hash.get(FIELD_NICKNAME);
            Object role = hash.get(FIELD_ROLE);
            if (id == null || nickname == null || role == null) {
                return Optional.empty();
            }
            return Optional.of(new LoginUser(Long.parseLong(id.toString()), nickname.toString(),
                    UserRole.valueOf(role.toString())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
