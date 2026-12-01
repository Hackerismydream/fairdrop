package com.fairdrop.cs.interfaces;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fairdrop.cs.application.CsIds;
import com.fairdrop.cs.domain.CsRepository;

import jakarta.servlet.FilterChain;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class McpTokenFilterTest {
    @Test
    void anUnavailableCredentialStoreCanBeRetriedWithoutInvokingTheTool() throws Exception {
        var repo = mock(CsRepository.class);
        var filter = new McpTokenFilter(repo);
        var req = new MockHttpServletRequest("POST", "/internal/cs/mcp");
        req.setServletPath("/internal/cs/mcp");
        req.addHeader("Authorization", "Bearer synthetic-cs-session");
        var res = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        String hash = CsIds.hash("synthetic-cs-session");
        when(repo.byToken(hash)).thenThrow(new CannotGetJdbcConnectionException("fixture"));
        filter.doFilter(req, res, chain);
        assertThat(res.getStatus()).isEqualTo(503);
        assertThat(res.getHeader("Retry-After")).isEqualTo("2");
        assertThat(res.getContentAsString())
                .contains("SERVICE_BUSY")
                .doesNotContain("synthetic-cs-session");
        verify(repo).byToken(hash);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(chain);
    }
}
