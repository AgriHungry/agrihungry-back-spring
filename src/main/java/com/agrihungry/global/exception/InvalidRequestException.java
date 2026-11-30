package com.agrihungry.global.exception;

import java.util.List;
import lombok.Getter;

/** 수동 검증에서 필드별 오류를 모아 400 {@code INVALID_INPUT}의 {@code errors}로 내리는 예외. */
@Getter
public class InvalidRequestException extends BusinessException {

    private final transient List<FieldErrorDetail> errors;

    public InvalidRequestException(String field, String message) {
        this(List.of(new FieldErrorDetail(field, message)));
    }

    public InvalidRequestException(List<FieldErrorDetail> errors) {
        super(ErrorCode.INVALID_INPUT);
        this.errors = List.copyOf(errors);
    }
}
