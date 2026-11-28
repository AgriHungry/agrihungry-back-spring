package com.agrihungry.global.exception;

import lombok.Getter;

/** 도메인 예외. 예외 클래스를 도메인마다 만들지 않고 {@link ErrorCode}로 구분한다. (41-5) */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /** 기본 메시지 대신 사용자에게 보여 줄 {@code detail}을 지정한다. 내부 정보는 넣지 않는다. */
    public BusinessException(ErrorCode errorCode, String detail) {
        super(detail);
        this.errorCode = errorCode;
    }
}
