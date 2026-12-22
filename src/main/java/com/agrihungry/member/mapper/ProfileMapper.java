package com.agrihungry.member.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 프로필·내 글·좋아요한 글 SQL(M-1·M-2·M-7~M-9). 엔티티 없이 기존 스키마(W06 member, W15 post·post_like, W23 follow)를 그대로 읽는다. SQL은
 * {@code mapper/member/ProfileMapper.xml}.
 *
 * <h2>통계 집계 기준(15 D32, API v2 §3 카운트)</h2>
 *
 * M-1과 M-7은 {@link #selectProfile} 한 쿼리를 함께 쓰므로 네 통계의 정의가 항상 같다.
 *
 * <ul>
 *   <li>{@code postCount}: 삭제되지 않은 본인 글 수. M-8 {@code totalElements}와 같다.
 *   <li>{@code receivedLikeCount}: 삭제되지 않은 본인 글에 달린 {@code post_like} 행 수. P-1·M-8 각 글의 {@code likeCount}(관계 행 수, 좋아요한 회원 상태
 *       무관) 합계와 같도록 같은 정의를 쓴다. 탈퇴 시 좋아요 관계 삭제는 탈퇴 서비스(W13·M-6)의 몫이며, 그 전까지 탈퇴 회원이 남긴 행도 P-1과 똑같이 센다.
 *   <li>{@code followingCount}·{@code followerCount}: 상대가 활성 회원인 {@code follow} 행 수. M-10·M-11 목록(비활성 상대 제외)과
 *       {@link FollowMapper#countActiveFollowers}와 같은 기준이다.
 * </ul>
 *
 * <p>프로필 조회는 이미지 URL을 만드는 데 스프링 빈이 필요해 {@link com.agrihungry.member.repository.ProfileReader}가 부른다
 * (docs/db/mybatis.md 2.1).
 */
@Mapper
public interface ProfileMapper {

    /** 프로필 한 건의 원본 열. {@code ProfileReader} 밖에서 쓰지 않는다. */
    record RawProfileRow(
            long memberId,
            String email,
            String nickname,
            String bio,
            String profileImageUrl,
            String profileImageKey,
            String role,
            String status,
            boolean hasPassword,
            LocalDateTime createdAt,
            long postCount,
            long receivedLikeCount,
            long followingCount,
            long followerCount,
            boolean viewerFollows) {}

    record MemberLock(String status, String nickname) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /** @param imageKey 서비스가 업로드한 객체 키. {@code null}이면 소유 객체가 없다(외부·이전 URL만 있을 수 있음) */
    record ProfileImageLock(String status, String imageKey, String imageUrl) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    // ---------------------------------------------------------------- 프로필(M-1·M-7)

    /**
     * {@code ProfileReader} 전용.
     *
     * @param viewerId 조회자. 게스트면 {@code null}이며 {@code viewerFollows}는 false다
     */
    Optional<RawProfileRow> selectProfile(@Param("memberId") long memberId, @Param("viewerId") Long viewerId);

    /** 연결 해제되지 않은 소셜 제공자(알파벳순, 중복 없음). 본인 응답(M-1) 전용이며 subject·제공자 이메일은 읽지 않는다. */
    List<String> linkedProviders(@Param("memberId") long memberId);

    default boolean isActive(long memberId) {
        return selectActiveMember(memberId) != null;
    }

    /** {@link #isActive} 전용. 없거나 비활성이면 {@code null}. 직접 부르지 않는다. */
    Integer selectActiveMember(@Param("memberId") long memberId);

    // ---------------------------------------------------------------- 수정(M-2)

    /** 회원 행을 배타 잠금으로 읽는다. 탈퇴(회원 행 {@code FOR UPDATE}·상태 UPDATE)와 직렬화된다. */
    Optional<MemberLock> lockForUpdate(@Param("memberId") long memberId);

    /** 다른 활성 회원이 쓰는 닉네임인지. 비교는 {@code active_nickname}의 콜레이션(대소문자 무시)을 따른다. */
    default boolean nicknameTakenByOther(String nickname, long memberId) {
        return selectOtherNicknameOwner(nickname, memberId) != null;
    }

    /** {@link #nicknameTakenByOther} 전용. 없으면 {@code null}. 직접 부르지 않는다. */
    Integer selectOtherNicknameOwner(@Param("nickname") String nickname, @Param("memberId") long memberId);

    /**
     * 활성 회원의 닉네임을 바꾼다. 동시에 같은 닉네임을 잡은 다른 회원이 먼저 커밋하면 {@code uk_member_active_nickname}이
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다.
     */
    void updateNickname(
            @Param("memberId") long memberId, @Param("nickname") String nickname, @Param("now") LocalDateTime now);

    /** {@code null}이면 자기소개를 지운다(15 D13). */
    void updateBio(@Param("memberId") long memberId, @Param("bio") String bio, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 프로필 이미지(M-3·M-4)

    /** 앱 전달 판정용: 활성 회원의 현재 객체 키. 비활성·없는 회원, 서비스 소유 이미지가 없는 회원은 빈 값이다. */
    Optional<String> activeProfileImageKey(@Param("memberId") long memberId);

    /** 회원 행을 배타 잠금으로 읽는다. M-2·탈퇴와 같은 회원 행 잠금으로 직렬화된다. */
    Optional<ProfileImageLock> lockProfileImage(@Param("memberId") long memberId);

    /** 키와 공개 URL을 함께 바꾼다. 둘 다 {@code null}이면 해제다. */
    void updateProfileImage(
            @Param("memberId") long memberId,
            @Param("imageKey") String imageKey,
            @Param("imageUrl") String imageUrl,
            @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 탈퇴(W13)

    /** 활성 회원을 탈퇴 상태로 바꾼다. {@code active_email}·{@code active_nickname}은 생성 컬럼이라 함께 풀린다. 회원 행을 잠근 트랜잭션에서 부른다. */
    void markWithdrawn(@Param("memberId") long memberId, @Param("now") LocalDateTime now);

    /** 활성 소셜 연결을 모두 해제해 {@code (provider, subject)} 유일성을 푼다. 행은 해제 상태로 남는다. */
    void unlinkSocialAccounts(@Param("memberId") long memberId, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 작성 글(M-8)

    long countPosts(@Param("memberId") long memberId);

    /** 작성일·ID 내림차순(API v2 M-8). {@code idx_post_member_id_created_at_id}를 역순으로 읽는다. */
    List<Long> postIds(@Param("memberId") long memberId, @Param("limit") int limit, @Param("offset") long offset);

    // ---------------------------------------------------------------- 좋아요한 글(M-9)

    /** 회원이 좋아요한 글 중 삭제되지 않은 글 수. 작성자가 탈퇴했어도 글이 남아 있으면 센다. */
    long countLikedPosts(@Param("memberId") long memberId);

    /**
     * 좋아요한 글을 게시글 작성일·ID 내림차순으로 읽는다(API v2: M-8/M-9 모두 게시글 작성일과 ID 내림차순). 좋아요 시각 순서가 아니다. (post_id, member_id)
     * 유일 키 때문에 같은 글이 두 번 나오지 않는다.
     */
    List<Long> likedPostIds(@Param("memberId") long memberId, @Param("limit") int limit, @Param("offset") long offset);
}
