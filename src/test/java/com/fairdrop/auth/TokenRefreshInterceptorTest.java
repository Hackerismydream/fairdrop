package com.fairdrop.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.fairdrop.user.UserRole;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 异步接口（登记）下的 ThreadLocal 清理：请求线程交还给 Tomcat 时，afterCompletion 不会被调用。 */
class TokenRefreshInterceptorTest {

    private final TokenStore tokenStore = mock(TokenStore.class);
    private final TokenRefreshInterceptor interceptor = new TokenRefreshInterceptor(tokenStore);

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    @Test
    void asyncHandlingStarted_clearsTheThreadLocal() {
        UserContext.set(new LoginUser(1, "u", UserRole.USER));
        interceptor.afterConcurrentHandlingStarted(new MockHttpServletRequest(), new MockHttpServletResponse(), null);
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void asyncRedispatch_doesNotLookUpTheTokenAgain() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setDispatcherType(DispatcherType.ASYNC);
        request.addHeader("Authorization", "Bearer " + "A".repeat(43));
        UserContext.set(new LoginUser(1, "leftover", UserRole.USER));

        interceptor.preHandle(request, new MockHttpServletResponse(), null);

        assertThat(UserContext.get()).isNull();
        verify(tokenStore, never()).findAndRefresh(anyString());
    }
}
