package com.fairdrop.auth;

import com.fairdrop.common.BizException;

/**
 * 当前请求的登录用户，存在 ThreadLocal 里。
 *
 * <p>由 {@link TokenRefreshInterceptor} 在请求开始时放入、在 afterCompletion 里清掉。
 * Tomcat 的线程是复用的，不清理的话，下一个落在同一线程上的匿名请求会读到上一个人的身份。
 */
public final class UserContext {

    private static final ThreadLocal<LoginUser> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    /** 当前登录用户，未登录时为 null。 */
    public static LoginUser get() {
        return CURRENT.get();
    }

    /** 当前登录用户，未登录时抛 401。 */
    public static LoginUser require() {
        LoginUser user = CURRENT.get();
        if (user == null) {
            throw BizException.unauthorized("请先登录");
        }
        return user;
    }

    static void set(LoginUser user) {
        CURRENT.set(user);
    }

    static void clear() {
        CURRENT.remove();
    }
}
