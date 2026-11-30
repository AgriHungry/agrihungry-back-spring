package com.agrihungry.member.domain;

import com.agrihungry.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 회원. 스키마: {@code V202611301000__create_member.sql}, 설계: {@code docs/db/member-auth.md}.
 *
 * <p>{@code active_email}·{@code active_nickname} 생성 컬럼은 DB가 관리하므로 매핑하지 않는다.
 */
@Getter
@Entity
@Table(name = "member")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String email;

    private LocalDateTime emailVerifiedAt;

    private String passwordHash;

    @Column(nullable = false, length = 12)
    private String nickname;

    private String bio;

    @Column(length = 512)
    private String profileImageUrl;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private MemberRole role;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private MemberStatus status;

    @Column(nullable = false)
    private int authVersion;

    private LocalDateTime withdrawnAt;

    @Builder
    private Member(String email, LocalDateTime emailVerifiedAt, String passwordHash, String nickname, MemberRole role) {
        this.email = email;
        this.emailVerifiedAt = emailVerifiedAt;
        this.passwordHash = passwordHash;
        this.nickname = nickname;
        this.role = role != null ? role : MemberRole.USER;
        this.status = MemberStatus.ACTIVE;
        this.authVersion = 0;
    }

    public boolean isActive() {
        return status == MemberStatus.ACTIVE;
    }

    /** 탈퇴 상태로 바꾼다. 같은 트랜잭션에서 소셜 계정 연결 해제와 세션 폐기 기록을 함께 처리한다(W13). */
    public void withdraw(LocalDateTime now) {
        this.status = MemberStatus.WITHDRAWN;
        this.withdrawnAt = now;
    }
}
