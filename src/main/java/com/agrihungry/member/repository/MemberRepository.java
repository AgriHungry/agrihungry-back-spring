package com.agrihungry.member.repository;

import com.agrihungry.member.domain.Member;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    /**
     * 활성 회원의 이메일 수(0 또는 1). UNIQUE 인덱스가 걸린 생성 컬럼 {@code active_email}(활성일 때만 값, 아니면 NULL)로 조회한다. 비교는
     * 컬럼 콜레이션(utf8mb4_0900_ai_ci)을 따른다.
     */
    @Query(value = "SELECT COUNT(*) FROM member WHERE active_email = :email", nativeQuery = true)
    long countActiveByEmail(@Param("email") String email);

    /** 활성 회원의 닉네임 수(0 또는 1). 인덱스가 걸린 {@code active_nickname}으로 조회한다. */
    @Query(value = "SELECT COUNT(*) FROM member WHERE active_nickname = :nickname", nativeQuery = true)
    long countActiveByNickname(@Param("nickname") String nickname);
}
