package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.ValidPassword;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** A-12 요청. 새 비밀번호는 가입과 같은 규칙이며 증명을 소비하기 전에 검증된다. */
public record PasswordResetRequest(
        @NotEmpty(message = "재설정 토큰이 필요합니다.") @Size(max = 200, message = "재설정 토큰이 너무 깁니다.")
        String resetToken,

        @ValidPassword String newPassword) {

    /** 로그·예외 메시지에 토큰·비밀번호가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "PasswordResetRequest[]";
    }
}
