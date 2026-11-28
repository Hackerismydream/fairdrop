package com.fairdrop.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;

/** 从 Authorization: Bearer &lt;token&gt; 里取出 token，格式不对就当没带。 */
final class BearerToken {

    private static final String PREFIX = "Bearer ";
    /** TokenStore 生成的是 32 字节随机数的 base64url（无填充），固定 43 个字符。 */
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private BearerToken() {
    }

    static Optional<String> from(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return Optional.empty();
        }
        String token = header.substring(PREFIX.length()).trim();
        return FORMAT.matcher(token).matches() ? Optional.of(token) : Optional.empty();
    }
}
