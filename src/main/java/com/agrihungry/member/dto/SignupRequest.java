package com.agrihungry.member.dto;

import com.agrihungry.member.domain.MemberInputPolicy;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * 이메일 가입 요청. 필수 약관 동의 여부는 서비스에서 {@code TERMS_REQUIRED}로 검증한다.
 *
 * @param agreements 약관 동의. 없거나 terms·privacy가 true가 아니면 가입할 수 없다. {@code documentVersion}은 가입 화면이 실제로 보여 준 문서
 *     묶음 버전이며 {@code app.signup-consent} 설정으로 검증한다.
 */
public record SignupRequest(
        @ValidEmail String email,
        @ValidPassword String password,

        @NotNull(message = "닉네임을 입력해 주세요.")
        @Pattern(regexp = MemberInputPolicy.NICKNAME_REGEX, message = MemberInputPolicy.NICKNAME_MESSAGE)
        String nickname,

        Agreements agreements) {

    /** terms·privacy는 필수, marketing은 선택(없으면 false). documentVersion의 필수 여부는 설정을 따른다. */
    public record Agreements(
            @JsonDeserialize(using = StrictBooleanDeserializer.class)
            Boolean terms,

            @JsonDeserialize(using = StrictBooleanDeserializer.class)
            Boolean privacy,

            @JsonDeserialize(using = StrictBooleanDeserializer.class)
            Boolean marketing,

            @JsonDeserialize(using = StrictStringDeserializer.class)
            String documentVersion) {

        public boolean requiredAccepted() {
            return Boolean.TRUE.equals(terms) && Boolean.TRUE.equals(privacy);
        }

        public boolean marketingAccepted() {
            return Boolean.TRUE.equals(marketing);
        }
    }

    /** 로그·예외 메시지에 비밀번호가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "SignupRequest[email=" + email + ", nickname=" + nickname + "]";
    }
}
