package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.RawProfileRow;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 이미지 URL이 필요한 프로필 조회(M-1·M-7). SQL과 통계 정의는 {@link ProfileMapper}에 있고 여기서는 원본 열 행을 계약의 행으로 바꾸기만 한다(URL 계산에 스프링 빈
 * {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2.1). SQL이나 조건 로직을 더하지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class ProfileReader {

    private final ProfileMapper profiles;
    private final ProfileImageUrls profileImages;

    /** 회원 기본 정보와 D32 통계, 조회자의 팔로우 여부. 비활성 회원도 행을 돌려주므로 노출 여부는 서비스가 정한다. */
    public record ProfileRow(
            long memberId,
            String email,
            String nickname,
            String bio,
            String profileImageUrl,
            String role,
            String status,
            boolean hasPassword,
            LocalDateTime createdAt,
            long postCount,
            long receivedLikeCount,
            long followingCount,
            long followerCount,
            boolean viewerFollows) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /**
     * @param viewerId 조회자. 게스트면 {@code null}이며 {@code viewerFollows}는 false다
     */
    public Optional<ProfileRow> profile(long memberId, Long viewerId) {
        return profiles.selectProfile(memberId, viewerId).map(this::profileRow);
    }

    private ProfileRow profileRow(RawProfileRow row) {
        return new ProfileRow(
                row.memberId(),
                row.email(),
                row.nickname(),
                row.bio(),
                profileImages.read(row.memberId(), row.profileImageKey(), row.profileImageUrl()),
                row.role(),
                row.status(),
                row.hasPassword(),
                row.createdAt(),
                row.postCount(),
                row.receivedLikeCount(),
                row.followingCount(),
                row.followerCount(),
                row.viewerFollows());
    }
}
