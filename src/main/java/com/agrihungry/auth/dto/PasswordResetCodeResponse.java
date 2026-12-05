package com.agrihungry.auth.dto;

/** A-10 응답(대상 여부와 관계없이 같다). A-13도 같은 {@code {expiresIn}} 형태로 쓴다. */
public record PasswordResetCodeResponse(long expiresIn) {}
