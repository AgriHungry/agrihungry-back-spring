package com.agrihungry.member.domain;

import com.agrihungry.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 소셜 로그인 계정. 기존 계정은 {@code (provider, subject)}로 식별한다. 스키마: {@code
 * V202611301010__create_social_account.sql}.
 */
@Getter
@Entity
@Table(name = "social_account")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SocialAccount extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false)
    private Member member;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private SocialProvider provider;

    @Column(nullable = false)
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

    /** 연결을 해제해 같은 (provider, subject)로 새 가입을 허용한다. 탈퇴 트랜잭션에서 호출한다. */
    public void unlink(LocalDateTime now) {
        this.unlinkedAt = now;
    }
}
