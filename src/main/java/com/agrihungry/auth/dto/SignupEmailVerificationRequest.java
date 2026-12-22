package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.StrictStringDeserializer;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tools.jackson.databind.annotation.JsonDeserialize;

/** A-14 요청. 형식이 틀린 코드(숫자 JSON 값 포함)는 실패 횟수에 넣지 않고 400 {@code INVALID_INPUT}이다. */
public record SignupEmailVerificationRequest(
        @JsonDeserialize(using = StrictStringDeserializer.class)
        @NotNull(message = "인증 코드를 입력해 주세요.")
        @Pattern(regexp = "[0-9]{6}", message = "인증 코드는 6자리 숫자입니다.")
        String code) {

    /** 로그·예외 메시지에 코드가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "SignupEmailVerificationRequest[]";
    }
}
