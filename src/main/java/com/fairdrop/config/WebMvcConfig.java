package com.fairdrop.config;

import com.fairdrop.auth.LoginRequiredInterceptor;
import com.fairdrop.auth.TokenRefreshInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 双拦截器：第 0 层续期 + 放 ThreadLocal，第 1 层判断要不要登录、要不要管理员。
 * 两层都拦 /**，不靠路径白名单决定谁不用登录，白名单由 @PublicApi 注解表达。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final TokenRefreshInterceptor tokenRefreshInterceptor;
    private final LoginRequiredInterceptor loginRequiredInterceptor;

    public WebMvcConfig(TokenRefreshInterceptor tokenRefreshInterceptor,
                        LoginRequiredInterceptor loginRequiredInterceptor) {
        this.tokenRefreshInterceptor = tokenRefreshInterceptor;
        this.loginRequiredInterceptor = loginRequiredInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(tokenRefreshInterceptor).addPathPatterns("/**").excludePathPatterns("/internal/**").order(0);
        registry.addInterceptor(loginRequiredInterceptor).addPathPatterns("/**")
                // /error 是框架转发错误用的，拦了会把 404/500 变成 401
                .excludePathPatterns("/error", "/internal/**")
                .order(1);
    }
}
