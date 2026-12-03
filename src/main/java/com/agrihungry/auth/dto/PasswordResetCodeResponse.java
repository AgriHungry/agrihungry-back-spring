package com.agrihungry.auth.dto;

/** A-10 응답. 대상 여부와 관계없이 같다. */
public record PasswordResetCodeResponse(long expiresIn) {}
