package com.agrihungry.auth.dto;

/** A-11 응답. */
public record PasswordResetTokenResponse(String resetToken, long expiresIn) {

    @Override
    public String toString() {
        return "PasswordResetTokenResponse[]";
    }
}
