package com.agrihungry.member.dto;

import com.agrihungry.member.domain.MemberInputPolicy;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 소셜 최초 가입(A-9) 요청. 이메일·제공자·subject는 받지 않는다(가입 증명 쿠키에서만 온다). 본문에 그런 필드가 있어도 무시한다. 닉네임·약관 규칙은 이메일 가입(A-3)과
 * 같다.
 *
 * @param agreements 약관 동의. 필수 동의·문서 버전 검증은 서비스에서 {@code TERMS_REQUIRED}·{@code TERMS_VERSION_MISMATCH}로 한다
 */
public record SocialSignupRequest(
        @NotNull(message = "닉네임을 입력해 주세요.")
        @Pattern(regexp = MemberInputPolicy.NICKNAME_REGEX, message = MemberInputPolicy.NICKNAME_MESSAGE)
        String nickname,

        SignupRequest.Agreements agreements) {}
