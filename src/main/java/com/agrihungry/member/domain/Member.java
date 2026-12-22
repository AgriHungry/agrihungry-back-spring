package com.agrihungry.member.domain;

import com.agrihungry.global.entity.BaseTimeEntity;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원. 스키마: {@code V202611301000__create_member.sql}, 설계: {@code docs/db/member-auth.md}.
 *
 * <p>{@code MemberMapper}가 읽고 쓰는 객체다. 필드를 바꿔도 저장되지 않는다. 가입 뒤의 갱신은 전용 매퍼 문장이 한다. {@code active_email}·
 * {@code active_nickname} 생성 컬럼은 DB가 관리하므로 담지 않는다.
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member extends BaseTimeEntity {

    private Long id;

    private String email;

    private LocalDateTime emailVerifiedAt;

    private String passwordHash;

    private String nickname;

    private String bio;

    private String profileImageUrl;

    private MemberRole role;

    private MemberStatus status;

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
}
