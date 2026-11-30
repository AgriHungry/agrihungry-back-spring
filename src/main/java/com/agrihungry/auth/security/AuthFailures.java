package com.agrihungry.auth.security;

import com.agrihungry.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Bearer 필터가 판정한 실패 사유를 요청에 기록해 두었다가, 인증이 필요한 경로에서만 응답으로 바꾼다. 공개·선택 인증 경로는 실패한 토큰이 있어도 비로그인으로 처리한다.
 */
public final class AuthFailures {

    static final String ATTRIBUTE = AuthFailures.class.getName() + ".code";

    private AuthFailures() {}

    static void record(HttpServletRequest request, ErrorCode code) {
        request.setAttribute(ATTRIBUTE, code);
    }

    /** 기록된 사유. 토큰이 없었으면 {@code AUTH_UNAUTHORIZED}. */
    public static ErrorCode from(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof ErrorCode code ? code : ErrorCode.AUTH_UNAUTHORIZED;
    }
}
