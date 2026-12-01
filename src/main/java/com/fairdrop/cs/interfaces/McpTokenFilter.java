package com.fairdrop.cs.interfaces;

import com.fairdrop.common.*;
import com.fairdrop.cs.application.CsIds;
import com.fairdrop.cs.domain.CsRepository;

import jakarta.servlet.*;
import jakarta.servlet.http.*;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@Order(-100)
class McpTokenFilter extends OncePerRequestFilter {
    private final CsRepository repo;

    McpTokenFilter(CsRepository repo) {
        this.repo = repo;
    }

    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        if (!"/internal/cs/mcp".equals(req.getServletPath())) {
            chain.doFilter(req, res);
            return;
        }
        var header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            res.setStatus(401);
            return;
        }
        String hash = CsIds.hash(header.substring(7));
        try {
            if (repo.byToken(hash).isEmpty()) {
                res.setStatus(401);
                return;
            }
        } catch (RuntimeException e) {
            if (DependencyFailures.classify(e).isEmpty()) throw e;
            res.setStatus(503);
            res.setHeader("Retry-After", "2");
            res.setContentType("application/problem+json");
            res.getWriter().write("{\"code\":\"SERVICE_BUSY\"}");
            return;
        }
        req.setAttribute("csTokenHash", hash);
        chain.doFilter(req, res);
    }
}
