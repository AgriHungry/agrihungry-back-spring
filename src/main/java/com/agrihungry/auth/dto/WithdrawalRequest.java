package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.StrictBooleanDeserializer;
import com.agrihungry.member.dto.StrictStringDeserializer;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * M-6 요청. {@code {agreed:true,password}} 또는 {@code {agreed:true,reauthToken}}이다. {@code agreed}는 JSON {@code true}만 받고, 두 증명 중 정확히 하나가 있어야
 * 한다({@code null}은 생략과 같다). 비밀번호는 정책 검증 없이 그대로 대조하며 공백을 제거하지 않는다.
 */
public record WithdrawalRequest(
        @NotNull(message = "탈퇴에 동의해 주세요.")
        @AssertTrue(message = "탈퇴에 동의해 주세요.")
        @JsonDeserialize(using = StrictBooleanDeserializer.class)
        Boolean agreed,

        @Size(min = 1, max = 1000, message = "비밀번호 길이가 올바르지 않습니다.")
        @JsonDeserialize(using = StrictStringDeserializer.class)
        String password,

        @Size(min = 1, max = 1000, message = "재인증 정보 길이가 올바르지 않습니다.")
        @JsonDeserialize(using = StrictStringDeserializer.class)
        String reauthToken) {

    @JsonIgnore
    @AssertTrue(message = "password와 reauthToken 중 하나만 보내 주세요.")
    public boolean isSingleProof() {
        return (password == null) != (reauthToken == null);
    }

    /** 로그·예외 메시지에 비밀번호·토큰이 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "WithdrawalRequest[]";
    }
}
