package com.agrihungry.global.exception;

/** 검증 실패 시 ProblemDetail의 {@code errors} 항목. */
public record FieldErrorDetail(String field, String message) {}
