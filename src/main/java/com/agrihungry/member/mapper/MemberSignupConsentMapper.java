package com.agrihungry.member.mapper;

import com.agrihungry.member.domain.MemberSignupConsent;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 가입 동의 기록 저장(회원당 1건, 가입 뒤에는 바꾸지 않는다). SQL은 {@code mapper/member/MemberSignupConsentMapper.xml}. */
@Mapper
public interface MemberSignupConsentMapper {

    /**
     * 저장된 회원의 동의 기록을 저장하고 {@code consent}에 생성·수정 시각을 채운다.
     *
     * @param now KST 벽시계 시각
     */
    default void insert(MemberSignupConsent consent, LocalDateTime now) {
        consent.markCreated(now);
        insertRow(consent);
    }

    /** {@link #insert} 전용. 직접 부르지 않는다. */
    void insertRow(@Param("consent") MemberSignupConsent consent);
}
