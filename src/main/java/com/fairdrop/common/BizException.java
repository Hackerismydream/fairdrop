package com.fairdrop.common;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 业务异常：带 HTTP 状态码和一个稳定的错误码（给前端判断用），message 是给用户看的中文提示。
 * 由 {@link GlobalExceptionHandler} 转成 RFC 9457 Problem Details 响应。
 */
public class BizException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Long retryAfterSeconds;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public BizException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    private BizException(HttpStatus status, String code, String message, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static BizException badRequest(String code, String message) {
        return new BizException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static BizException unauthorized(String message) {
        return new BizException(HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED, message);
    }

    public static BizException forbidden(String code, String message) {
        return new BizException(HttpStatus.FORBIDDEN, code, message);
    }

    public static BizException notFound(String code, String message) {
        return new BizException(HttpStatus.NOT_FOUND, code, message);
    }

    public static BizException conflict(String code, String message) {
        return new BizException(HttpStatus.CONFLICT, code, message);
    }

    public static BizException tooManyRequests(String code, String message, long retryAfterSeconds) {
        return new BizException(HttpStatus.TOO_MANY_REQUESTS, code, message, retryAfterSeconds);
    }

    public static BizException serviceUnavailable(String code, String message) {
        return new BizException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    /**
     * 给 Problem Details 加一个扩展字段（和 code 并列）。值为 null 时不加。
     * 扩展字段只能加，不能改名或删：前端和别的调用方可能已经在读。
     */
    public BizException with(String name, Object value) {
        if (value != null) {
            properties.put(name, value);
        }
        return this;
    }

    public Map<String, Object> properties() {
        return Collections.unmodifiableMap(properties);
    }

    /** 429 时告诉客户端多少秒后再试，其他情况为 null。 */
    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
