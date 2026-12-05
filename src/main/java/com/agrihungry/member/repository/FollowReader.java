package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.FollowMapper.Direction;
import com.agrihungry.member.mapper.FollowMapper.RawMemberRow;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 상대 회원의 이미지 URL이 필요한 팔로워·팔로잉 목록 조회. SQL은 {@link FollowMapper}에 있고 여기서는 원본 열 행을 계약의 행으로 바꾸기만 한다(URL 계산에 스프링 빈
 * {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2.1). SQL이나 조건 로직을 더하지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class FollowReader {

    private final FollowMapper follows;
    private final ProfileImageUrls profileImages;

    /** 목록 한 줄. {@code followId}·{@code followedAt}은 커서 위치(관계 행)이고 나머지는 상대 회원이다. */
    public record MemberRow(
            long followId,
            LocalDateTime followedAt,
            long memberId,
            String nickname,
            String bio,
            String profileImageUrl,
            boolean viewerFollows) {}

    /** 인자와 정렬은 {@link FollowMapper#selectPage}와 같다. */
    public List<MemberRow> page(
            Direction direction, long ownerId, Long viewerId, LocalDateTime afterCreatedAt, Long afterId, int limit) {
        return follows.selectPage(direction, ownerId, viewerId, afterCreatedAt, afterId, limit).stream()
                .map(this::memberRow)
                .toList();
    }

    private MemberRow memberRow(RawMemberRow row) {
        return new MemberRow(
                row.followId(),
                row.followedAt(),
                row.memberId(),
                row.nickname(),
                row.bio(),
                profileImages.read(row.memberId(), row.profileImageKey(), row.profileImageUrl()),
                row.viewerFollows());
    }
}
