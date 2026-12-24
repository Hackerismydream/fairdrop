package com.fairdrop.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标在 Controller 方法或类上，表示这个接口不需要登录。
 *
 * <p>默认所有接口都要登录，只有显式标了这个注解的才放行（默认拒绝）。原版黑马点评是反过来的：
 * 拦截器里列一串不拦的路径，漏写一条或写宽一条（比如 /shop/**），管理接口就对匿名用户开放了。
 *
 * <p>/api/admin/** 下的接口即使标了这个注解也仍然要求 ADMIN，见 {@link LoginRequiredInterceptor}。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface PublicApi {
}
