package com.agrihungry.auth.dto;

import com.agrihungry.member.dto.StrictStringDeserializer;
import com.agrihungry.member.dto.ValidEmail;
import tools.jackson.databind.annotation.JsonDeserialize;

/** A-13 요청. A-3·A-10과 같은 이메일 규칙. 문자열이 아닌 JSON 값은 400이다. */
public record SignupEmailCodeRequest(
        @JsonDeserialize(using = StrictStringDeserializer.class) @ValidEmail
        String email) {

    @Override
    public String toString() {
        return "SignupEmailCodeRequest[]";
    }
}
