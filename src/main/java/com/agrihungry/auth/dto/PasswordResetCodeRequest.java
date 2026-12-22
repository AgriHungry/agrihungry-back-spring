package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.ValidEmail;

/** A-10 요청. */
public record PasswordResetCodeRequest(@ValidEmail String email) {

    @Override
    public String toString() {
        return "PasswordResetCodeRequest[]";
    }
}
