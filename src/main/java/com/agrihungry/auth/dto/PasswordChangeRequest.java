package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.ValidPassword;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** M-5 요청. 현재 비밀번호는 정책 검증 없이 그대로 대조하고, 새 비밀번호는 가입과 같은 규칙이다. 공백은 제거하지 않는다. */
public record PasswordChangeRequest(
        @NotEmpty(message = "현재 비밀번호를 입력해 주세요.") @Size(max = 1000, message = "비밀번호가 너무 깁니다.")
        String currentPassword,

        @ValidPassword String newPassword) {

    /** 로그·예외 메시지에 비밀번호가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "PasswordChangeRequest[]";
    }
}
