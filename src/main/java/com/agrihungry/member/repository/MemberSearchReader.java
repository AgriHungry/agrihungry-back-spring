package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.member.mapper.MemberSearchMapper;
import com.agrihungry.member.mapper.MemberSearchMapper.RawMemberMatch;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * M-14 닉네임 접두 검색. SQL과 검색어 이스케이프는 {@link MemberSearchMapper}에 있고 여기서는 원본 열 행을 계약의 행으로 바꾸기만 한다(URL 계산에 스프링 빈
 * {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2.1).
 */
@Repository
@RequiredArgsConstructor
public class MemberSearchReader {

    private final MemberSearchMapper members;
    private final ProfileImageUrls profileImages;

    public record MemberMatch(long memberId, String nickname, String profileImageUrl) {}

    /** 활성 회원만, 닉네임·ID 오름차순 최대 {@code limit}건. */
    public List<MemberMatch> searchActiveByNicknamePrefix(String prefix, int limit) {
        return members.selectActiveByNicknamePrefix(prefix, limit).stream()
                .map(this::memberMatch)
                .toList();
    }

    private MemberMatch memberMatch(RawMemberMatch row) {
        return new MemberMatch(
                row.memberId(),
                row.nickname(),
                profileImages.read(row.memberId(), row.profileImageKey(), row.profileImageUrl()));
    }
}
