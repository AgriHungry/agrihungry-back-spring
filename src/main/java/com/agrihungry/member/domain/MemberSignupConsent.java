package com.agrihungry.member.domain;

import com.agrihungry.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 이메일 가입 시점의 약관 동의 기록(회원당 1건). 스키마: {@code V202612010900__create_member_signup_consent.sql}.
 *
 * <p>약관 문구·정책 버전은 미확정이라 저장하지 않는다.
 */
@Getter
@Entity
@Table(name = "member_signup_consent")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberSignupConsent extends BaseTimeEntity {

    @Id
    private Long memberId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id")
    private Member member;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(nullable = false)
    private boolean termsAccepted;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(nullable = false)
    private boolean privacyAccepted;

    @JdbcTypeCode(SqlTypes.TINYINT)
    @Column(nullable = false)
    private boolean marketingAccepted;

    @Column(nullable = false)
    private LocalDateTime acceptedAt;

    /** 필수 약관(이용약관·개인정보 처리방침)에 동의한 가입 기록을 만든다. */
    public static MemberSignupConsent accepted(Member member, boolean marketing, LocalDateTime acceptedAt) {
        MemberSignupConsent consent = new MemberSignupConsent();
        consent.member = member;
        consent.termsAccepted = true;
        consent.privacyAccepted = true;
        consent.marketingAccepted = marketing;
        consent.acceptedAt = acceptedAt;
        return consent;
    }
}
