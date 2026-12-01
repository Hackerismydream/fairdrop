package com.fairdrop.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class InternalPort extends OncePerRequestFilter
        implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private final Connector internal;

    public InternalPort(
            @Value("${fairdrop.internal.enabled:false}") boolean enabled,
            @Value("${fairdrop.cs.enabled:false}") boolean cs,
            @Value("${fairdrop.internal.port:-1}") int port,
            @Value("${server.port:8080}") int publicPort) {
        if (cs && !enabled) throw new IllegalArgumentException("客服需要启用内部端口");
        internal = enabled ? new Connector("org.apache.coyote.http11.Http11NioProtocol") : null;
        if (enabled) {
            internal.setPort(port < 0 ? (publicPort == 0 ? 0 : publicPort + 1) : port);
            internal.setProperty("address", "127.0.0.1");
        }
    }

    public int port() {
        return internal == null ? -1 : internal.getLocalPort();
    }

    public void customize(TomcatServletWebServerFactory server) {
        if (internal != null) server.addAdditionalTomcatConnectors(internal);
    }

    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        String path = req.getServletPath();
        if (path.isEmpty()) path = req.getRequestURI().substring(req.getContextPath().length());
        if ((req.getLocalPort() == port()) != path.startsWith("/internal/")) {
            res.setStatus(404);
            return;
        }
        chain.doFilter(req, res);
    }
}
