package com.agrihungry.member.mapper;

import com.agrihungry.member.domain.SocialAccount;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 소셜 계정 연결 저장. 조회는 {@code MemberMapper.findByActiveSocialIdentity}·{@code ProfileMapper.linkedProviders}, 해제는
 * {@code ProfileMapper.unlinkSocialAccounts}가 한다. SQL은 {@code mapper/member/SocialAccountMapper.xml}.
 */
@Mapper
public interface SocialAccountMapper {

    /**
     * 저장된 회원의 새 연결을 저장하고 {@code account}에 생성한 ID와 생성·수정 시각을 채운다. 활성 {@code (provider, subject)}가 겹치면
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다.
     *
     * @param now KST 벽시계 시각
     */
    default void insert(SocialAccount account, LocalDateTime now) {
        account.markCreated(now);
        insertRow(account);
        if (account.getId() == null) {
            throw new IllegalStateException("생성한 소셜 계정 ID를 받지 못했습니다.");
        }
    }

    /** {@link #insert} 전용. 직접 부르지 않는다. */
    void insertRow(@Param("account") SocialAccount account);
}
