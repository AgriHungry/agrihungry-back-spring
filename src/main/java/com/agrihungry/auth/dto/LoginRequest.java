package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.ValidEmail;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** 로그인 요청. 비밀번호는 정책 검증 없이(공백 제거 없이) 그대로 대조한다. */
public record LoginRequest(
        @ValidEmail String email,

        @NotEmpty(message = "비밀번호를 입력해 주세요.") @Size(max = 1000, message = "비밀번호가 너무 깁니다.")
        String password) {

    /** 로그·예외 메시지에 비밀번호가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "LoginRequest[]";
    }
}
