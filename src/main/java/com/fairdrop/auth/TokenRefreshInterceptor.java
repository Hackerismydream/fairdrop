package com.fairdrop.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 第一层拦截器，拦所有请求，只做两件事，从不拦截：
 * <ol>
 *   <li>带了有效 token：把用户放进 {@link UserContext}，并把 token 有效期续满；</li>
 *   <li>请求结束（无论成功还是异常）：清掉 ThreadLocal。</li>
 * </ol>
 * 要不要登录由第二层 {@link LoginRequiredInterceptor} 判断。拆成两层是为了让公开接口也能续期：
 * 用户一直在逛公开页面时，token 不会因为「没访问需要登录的接口」而过期。
 */
@Component
public class TokenRefreshInterceptor implements HandlerInterceptor {

    private final TokenStore tokenStore;

    public TokenRefreshInterceptor(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 防御：万一上一个请求没清干净，先清再放
        UserContext.clear();
        BearerToken.from(request)
                .flatMap(tokenStore::findAndRefresh)
                .ifPresent(UserContext::set);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        UserContext.clear();
    }
}
