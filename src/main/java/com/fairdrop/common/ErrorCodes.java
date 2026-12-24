package com.fairdrop.common;

/** 跨模块共用的错误码。各模块自己的错误码就近写在抛出的地方。 */
public final class ErrorCodes {

    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    /** 请求体读不出来：不是合法的 JSON，或者字段类型不对（比如款式 id 传了 1.5、"abc"）。 */
    public static final String INVALID_REQUEST_BODY = "INVALID_REQUEST_BODY";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    public static final String SERVICE_BUSY = "SERVICE_BUSY";
    public static final String ASYNC_TIMEOUT = "ASYNC_TIMEOUT";

    private ErrorCodes() {
    }
}
