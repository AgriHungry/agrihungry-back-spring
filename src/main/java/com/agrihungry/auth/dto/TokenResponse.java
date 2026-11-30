package com.agrihungry.auth.dto;

import com.agrihungry.auth.service.AuthService.TokenIssue;

/**
 * A-4·A-5 응답. refresh token은 본문에 없고 HttpOnly 쿠키로만 내려간다.
 *
 * @param expiresIn access token 남은 수명(초)
 */
public record TokenResponse(String accessToken, String tokenType, long expiresIn) {

    public static TokenResponse from(TokenIssue issue) {
        return new TokenResponse(
                issue.access().value(), "Bearer", issue.access().expiresInSeconds());
    }

    @Override
    public String toString() {
        return "TokenResponse[expiresIn=" + expiresIn + "]";
    }
}
