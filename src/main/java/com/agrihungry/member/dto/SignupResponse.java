package com.agrihungry.member.dto;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.member.domain.Member;
import java.time.format.DateTimeFormatter;

/** 가입 응답. 토큰·세션 정보는 포함하지 않는다. {@code createdAt}은 {@code +09:00} 오프셋의 ISO-8601 문자열이다. */
public record SignupResponse(Long memberId, String email, String nickname, String createdAt) {

    public static SignupResponse from(Member member) {
        return new SignupResponse(
                member.getId(),
                member.getEmail(),
                member.getNickname(),
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                        member.getCreatedAt().atZone(JpaAuditingConfig.KST)));
    }
}
