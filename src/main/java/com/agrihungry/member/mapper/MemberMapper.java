package com.agrihungry.member.mapper;

import com.agrihungry.member.domain.Member;
import java.time.LocalDateTime;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 회원의 가입 저장과 로그인·인증 조회. 읽은 {@link Member}를 바꿔도 저장되지 않는다. 가입 뒤의 갱신은 {@code ProfileMapper}·{@code MemberPasswordMapper}가
 * 한다. SQL은 {@code mapper/member/MemberMapper.xml}.
 */
@Mapper
public interface MemberMapper {

    /** 상태와 무관하게 읽는다. 활성 확인은 호출자가 한다. */
    Optional<Member> findById(@Param("memberId") long memberId);

    /**
     * 활성 회원의 이메일 수(0 또는 1). UNIQUE 인덱스가 걸린 생성 컬럼 {@code active_email}(활성일 때만 값, 아니면 NULL)로 조회한다. 비교는
     * 컬럼 콜레이션(utf8mb4_0900_ai_ci)을 따른다.
     */
    long countActiveByEmail(@Param("email") String email);

    /** 로그인용. 활성 회원만 {@code active_email}로 조회한다(정규화된 이메일 전달). 탈퇴 회원은 나오지 않는다. */
    Optional<Member> findActiveByEmail(@Param("email") String email);

    /**
     * 활성(해제되지 않은) 소셜 연결의 회원. UNIQUE 인덱스가 걸린 {@code (provider, active_subject)}로 조회한다. 회원 상태는 호출자가 확인한다.
     *
     * @param provider {@code SocialProvider.name()}
     */
    Optional<Member> findByActiveSocialIdentity(@Param("provider") String provider, @Param("subject") String subject);

    /** 활성 회원의 닉네임 수(0 또는 1). 인덱스가 걸린 {@code active_nickname}으로 조회한다. */
    long countActiveByNickname(@Param("nickname") String nickname);

    /**
     * 새 회원을 저장하고 {@code member}에 생성한 ID와 생성·수정 시각을 채운다. 활성 이메일·닉네임이 겹치면
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다.
     *
     * @param now KST 벽시계 시각
     */
    default void insert(Member member, LocalDateTime now) {
        member.markCreated(now);
        insertRow(member);
        if (member.getId() == null) {
            throw new IllegalStateException("생성한 회원 ID를 받지 못했습니다.");
        }
    }

    /** {@link #insert} 전용. 직접 부르지 않는다. */
    void insertRow(@Param("member") Member member);
}
