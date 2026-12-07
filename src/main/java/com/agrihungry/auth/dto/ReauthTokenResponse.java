package com.agrihungry.auth.dto;

/** M-17 응답. {@code reauthToken}은 한 번만 발급되며 M-6에 한 번만 쓸 수 있다. {@code expiresIn}은 초. */
public record ReauthTokenResponse(String reauthToken, long expiresIn) {

    /** 로그·예외 메시지에 증명이 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "ReauthTokenResponse[expiresIn=" + expiresIn + "]";
    }
}
