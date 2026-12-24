package com.fairdrop.auth;

import com.fairdrop.common.BizException;
import com.fairdrop.common.ErrorCodes;
import com.fairdrop.common.GlobalExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 第二层拦截器：判断这个接口要不要登录、要不要管理员。
 *
 * <ul>
 *   <li>默认要登录；只有标了 {@link PublicApi} 的接口放行。</li>
 *   <li>路由在 /api/admin 下的接口要求 ADMIN，不看 {@link PublicApi}。</li>
 * </ul>
 *
 * <p>判断「是不是管理接口」用的是 Spring 匹配上的路由模板（比如 /api/admin/drops），不是原始 URL。
 * 原始 URL 可以被写成 /api;x=1/admin/drops 这类形式，Spring 照样路由到管理接口，
 * 但字符串前缀判断会认为它不是 /api/admin 开头，从而被绕过。
 *
 * <p>异步接口的结果出来后，Spring 会再分派一次（DispatcherType.ASYNC）。那一次直接放行：
 * 是否登录、是否管理员已经在第一次分派时判断过，处理器也不会再执行。
 */
@Component
public class LoginRequiredInterceptor implements HandlerInterceptor {

    static final String ADMIN_ROUTE_PREFIX = "/api/admin";

    private final ObjectMapper objectMapper;

    public LoginRequiredInterceptor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            return true;
        }
        if (!(handler instanceof HandlerMethod method)) {
            // 本项目关了静态资源映射，这里只会是框架内部的处理器
            return true;
        }
        LoginUser user = UserContext.get();
        boolean adminRoute = isAdminRoute(request);
        if (!adminRoute && isPublic(method)) {
            return true;
        }
        if (user == null) {
            if (Boolean.TRUE.equals(request.getAttribute(TokenRefreshInterceptor.AUTH_UNAVAILABLE))) {
                response.setHeader("Retry-After", "1");
                return reject(response, HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.SERVICE_BUSY, BizException.BUSY_DETAIL);
            }
            return reject(response, HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED, "请先登录");
        }
        if (adminRoute && !user.isAdmin()) {
            return reject(response, HttpStatus.FORBIDDEN, ErrorCodes.FORBIDDEN, "需要管理员权限");
        }
        return true;
    }

    private static boolean isAdminRoute(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern == null) {
            return false;
        }
        String p = pattern.toString();
        return p.equals(ADMIN_ROUTE_PREFIX) || p.startsWith(ADMIN_ROUTE_PREFIX + "/");
    }

    private static boolean isPublic(HandlerMethod method) {
        return method.hasMethodAnnotation(PublicApi.class)
                || method.getBeanType().isAnnotationPresent(PublicApi.class);
    }

    private boolean reject(HttpServletResponse response, HttpStatus status, String code, String detail)
            throws IOException {
        ProblemDetail body = GlobalExceptionHandler.problem(status, code, detail);
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), body);
        return false;
    }
}
