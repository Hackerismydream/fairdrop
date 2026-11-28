package com.fairdrop.common;

/** 跨模块共用的错误码。各模块自己的错误码就近写在抛出的地方。 */
public final class ErrorCodes {

    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private ErrorCodes() {
    }
}
