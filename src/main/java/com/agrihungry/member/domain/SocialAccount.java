package com.agrihungry.member.domain;

import com.agrihungry.global.entity.BaseTimeEntity;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 소셜 로그인 계정. 기존 계정은 {@code (provider, subject)}로 식별한다. 스키마: {@code
 * V202611301010__create_social_account.sql}.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SocialAccount extends BaseTimeEntity {

    private Long id;

    private Member member;

    private SocialProvider provider;

    private String subject;

    private String providerEmail;

    private LocalDateTime unlinkedAt;

    @Builder
    private SocialAccount(Member member, SocialProvider provider, String subject, String providerEmail) {
        this.member = member;
        this.provider = provider;
        this.subject = subject;
        this.providerEmail = providerEmail;
    }
}
