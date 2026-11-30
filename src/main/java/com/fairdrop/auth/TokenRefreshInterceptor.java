package com.fairdrop.auth;

import com.fairdrop.common.DependencyFailures;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

/**
 * 第一层拦截器，拦所有请求，只做两件事，从不拦截：
 * <ol>
 *   <li>带了有效 token：把用户放进 {@link UserContext}，并把 token 有效期续满；</li>
 *   <li>请求结束（无论成功还是异常）：清掉 ThreadLocal。</li>
 * </ol>
 * 要不要登录由第二层 {@link LoginRequiredInterceptor} 判断。拆成两层是为了让公开接口也能续期：
 * 用户一直在逛公开页面时，token 不会因为「没访问需要登录的接口」而过期。
 *
 * <p>异步接口（返回 CompletableFuture，比如登记）要多处理一处：处理器一返回 future，请求线程就交还给 Tomcat，
 * 这时 Spring 不调用 afterCompletion，而是调用 {@link #afterConcurrentHandlingStarted}，所以那里也要清 ThreadLocal，
 * 否则这条线程接的下一个请求会带着上一个人的身份。结果出来后 Spring 会再分派一次（DispatcherType.ASYNC），
 * 那一次不再查 token：处理器不会再执行，登录态早在第一次分派时就判断过了。
 */
@Component
public class TokenRefreshInterceptor implements AsyncHandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(TokenRefreshInterceptor.class);
    public static final String AUTH_UNAVAILABLE = TokenRefreshInterceptor.class.getName() + ".unavailable";

    private final TokenStore tokenStore;

    public TokenRefreshInterceptor(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 防御：万一上一个请求没清干净，先清再放
        UserContext.clear();
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            return true;
        }
        try {
            BearerToken.from(request).flatMap(tokenStore::findAndRefresh).ifPresent(UserContext::set);
        } catch (RuntimeException ex) {
            var match = DependencyFailures.classify(ex).orElseThrow(() -> ex);
            request.setAttribute(AUTH_UNAVAILABLE, true);
            log.warn("{}", DependencyFailures.describe(match, ex, DependencyFailures.requestOperation()));
        }
        return true;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        UserContext.clear();
    }
}
