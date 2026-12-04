package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 프로필·내 글·좋아요한 글 SQL(M-1·M-2·M-7~M-9). 엔티티 없이 기존 스키마(W06 member, W15 post·post_like, W23 follow)를 그대로 읽는다.
 *
 * <h2>통계 집계 기준(15 D32, API v2 §3 카운트)</h2>
 *
 * M-1과 M-7은 {@link #profile} 한 쿼리를 함께 쓰므로 네 통계의 정의가 항상 같다.
 *
 * <ul>
 *   <li>{@code postCount}: 삭제되지 않은 본인 글 수. M-8 {@code totalElements}와 같다.
 *   <li>{@code receivedLikeCount}: 삭제되지 않은 본인 글에 달린 {@code post_like} 행 수. P-1·M-8 각 글의 {@code likeCount}(관계 행 수, 좋아요한 회원 상태
 *       무관) 합계와 같도록 같은 정의를 쓴다. 탈퇴 시 좋아요 관계 삭제는 탈퇴 서비스(W13·M-6)의 몫이며, 그 전까지 탈퇴 회원이 남긴 행도 P-1과 똑같이 센다.
 *   <li>{@code followingCount}·{@code followerCount}: 상대가 활성 회원인 {@code follow} 행 수. M-10·M-11 목록(비활성 상대 제외)과
 *       {@link FollowJdbcRepository#countActiveFollowers}와 같은 기준이다.
 * </ul>
 */
@Repository
@RequiredArgsConstructor
public class ProfileJdbcRepository {

    private static final String ACTIVE = "ACTIVE";

    private final NamedParameterJdbcTemplate jdbc;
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
            return ACTIVE.equals(status);
        }
    }

    public record MemberLock(String status, String nickname) {
        public boolean active() {
            return ACTIVE.equals(status);
        }
    }

    // ---------------------------------------------------------------- 프로필(M-1·M-7)

    /**
     * @param viewerId 조회자. 게스트면 {@code null}이며 {@code viewerFollows}는 false다
     */
    public Optional<ProfileRow> profile(long memberId, Long viewerId) {
        List<ProfileRow> rows = jdbc.query(
                "SELECT m.id, m.email, m.nickname, m.bio, m.profile_image_url, m.profile_image_key, m.role,"
                        + " m.status,"
                        + " m.password_hash IS NOT NULL AS has_password, m.created_at,"
                        + " (SELECT COUNT(*) FROM post p WHERE p.member_id = m.id AND p.deleted_at IS NULL)"
                        + " AS post_count,"
                        + " (SELECT COUNT(*) FROM post p JOIN post_like l ON l.post_id = p.id"
                        + " WHERE p.member_id = m.id AND p.deleted_at IS NULL) AS received_like_count,"
                        + " (SELECT COUNT(*) FROM follow f JOIN member o ON o.id = f.following_id AND o.status = :active"
                        + " WHERE f.follower_id = m.id) AS following_count,"
                        + " (SELECT COUNT(*) FROM follow f JOIN member o ON o.id = f.follower_id AND o.status = :active"
                        + " WHERE f.following_id = m.id) AS follower_count,"
                        + " EXISTS (SELECT 1 FROM follow v WHERE v.follower_id = :viewer AND v.following_id = m.id)"
                        + " AS viewer_follows"
                        + " FROM member m WHERE m.id = :id",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("viewer", viewerId, Types.BIGINT)
                        .addValue("active", ACTIVE),
                (rs, i) -> new ProfileRow(
                        rs.getLong("id"),
                        rs.getString("email"),
                        rs.getString("nickname"),
                        rs.getString("bio"),
                        profileImages.read(
                                rs.getLong("id"), rs.getString("profile_image_key"), rs.getString("profile_image_url")),
                        rs.getString("role"),
                        rs.getString("status"),
                        rs.getBoolean("has_password"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getLong("post_count"),
                        rs.getLong("received_like_count"),
                        rs.getLong("following_count"),
                        rs.getLong("follower_count"),
                        rs.getBoolean("viewer_follows")));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 연결 해제되지 않은 소셜 제공자(알파벳순, 중복 없음). 본인 응답(M-1) 전용이며 subject·제공자 이메일은 읽지 않는다. */
    public List<String> linkedProviders(long memberId) {
        return jdbc.queryForList(
                "SELECT DISTINCT provider FROM social_account WHERE member_id = :id AND unlinked_at IS NULL"
                        + " ORDER BY provider",
                new MapSqlParameterSource("id", memberId),
                String.class);
    }

    public boolean isActive(long memberId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE id = :id AND status = :active",
                        new MapSqlParameterSource().addValue("id", memberId).addValue("active", ACTIVE),
                        Integer.class)
                .isEmpty();
    }

    // ---------------------------------------------------------------- 수정(M-2)

    /** 회원 행을 배타 잠금으로 읽는다. 탈퇴(회원 행 {@code FOR UPDATE}·상태 UPDATE)와 직렬화된다. */
    public Optional<MemberLock> lockForUpdate(long memberId) {
        List<MemberLock> rows = jdbc.query(
                "SELECT status, nickname FROM member WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", memberId),
                (rs, i) -> new MemberLock(rs.getString("status"), rs.getString("nickname")));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 다른 활성 회원이 쓰는 닉네임인지. 비교는 {@code active_nickname}의 콜레이션(대소문자 무시)을 따른다. */
    public boolean nicknameTakenByOther(String nickname, long memberId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE active_nickname = :nickname AND id <> :id",
                        new MapSqlParameterSource()
                                .addValue("nickname", nickname)
                                .addValue("id", memberId),
                        Integer.class)
                .isEmpty();
    }

    /**
     * 활성 회원의 닉네임을 바꾼다. 동시에 같은 닉네임을 잡은 다른 회원이 먼저 커밋하면 {@code uk_member_active_nickname}이
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다.
     */
    public void updateNickname(long memberId, String nickname, LocalDateTime now) {
        jdbc.update(
                "UPDATE member SET nickname = :nickname, updated_at = :now WHERE id = :id AND status = :active",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("nickname", nickname)
                        .addValue("now", now)
                        .addValue("active", ACTIVE));
    }

    /** {@code null}이면 자기소개를 지운다(15 D13). */
    public void updateBio(long memberId, String bio, LocalDateTime now) {
        jdbc.update(
                "UPDATE member SET bio = :bio, updated_at = :now WHERE id = :id AND status = :active",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("bio", bio, Types.VARCHAR)
                        .addValue("now", now)
                        .addValue("active", ACTIVE));
    }

    // ---------------------------------------------------------------- 프로필 이미지(M-3·M-4)

    /** 앱 전달 판정용: 활성 회원의 현재 객체 키. 비활성·없는 회원, 서비스 소유 이미지가 없는 회원은 빈 값이다. */
    public Optional<String> activeProfileImageKey(long memberId) {
        return jdbc
                .queryForList(
                        "SELECT profile_image_key FROM member"
                                + " WHERE id = :id AND status = :active AND profile_image_key IS NOT NULL",
                        new MapSqlParameterSource().addValue("id", memberId).addValue("active", ACTIVE),
                        String.class)
                .stream()
                .findFirst();
    }

    /** @param imageKey 서비스가 업로드한 객체 키. {@code null}이면 소유 객체가 없다(외부·이전 URL만 있을 수 있음) */
    public record ProfileImageLock(String status, String imageKey, String imageUrl) {
        public boolean active() {
            return ACTIVE.equals(status);
        }
    }

    /** 회원 행을 배타 잠금으로 읽는다. M-2·탈퇴와 같은 회원 행 잠금으로 직렬화된다. */
    public Optional<ProfileImageLock> lockProfileImage(long memberId) {
        List<ProfileImageLock> rows = jdbc.query(
                "SELECT status, profile_image_key, profile_image_url FROM member WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", memberId),
                (rs, i) -> new ProfileImageLock(
                        rs.getString("status"), rs.getString("profile_image_key"), rs.getString("profile_image_url")));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 키와 공개 URL을 함께 바꾼다. 둘 다 {@code null}이면 해제다. */
    public void updateProfileImage(long memberId, String imageKey, String imageUrl, LocalDateTime now) {
        jdbc.update(
                "UPDATE member SET profile_image_key = :key, profile_image_url = :url, updated_at = :now"
                        + " WHERE id = :id AND status = :active",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("key", imageKey, Types.VARCHAR)
                        .addValue("url", imageUrl, Types.VARCHAR)
                        .addValue("now", now)
                        .addValue("active", ACTIVE));
    }

    // ---------------------------------------------------------------- 탈퇴(W13)

    /** 활성 회원을 탈퇴 상태로 바꾼다. {@code active_email}·{@code active_nickname}은 생성 컬럼이라 함께 풀린다. 회원 행을 잠근 트랜잭션에서 부른다. */
    public void markWithdrawn(long memberId, LocalDateTime now) {
        jdbc.update(
                "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = :now, updated_at = :now"
                        + " WHERE id = :id AND status = :active",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("now", now)
                        .addValue("active", ACTIVE));
    }

    /** 활성 소셜 연결을 모두 해제해 {@code (provider, subject)} 유일성을 푼다. 행은 해제 상태로 남는다. */
    public void unlinkSocialAccounts(long memberId, LocalDateTime now) {
        jdbc.update(
                "UPDATE social_account SET unlinked_at = :now, updated_at = :now"
                        + " WHERE member_id = :id AND unlinked_at IS NULL",
                new MapSqlParameterSource().addValue("id", memberId).addValue("now", now));
    }

    // ---------------------------------------------------------------- 작성 글(M-8)

    public long countPosts(long memberId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM post p WHERE p.member_id = :id AND p.deleted_at IS NULL",
                new MapSqlParameterSource("id", memberId),
                Long.class);
        return count == null ? 0 : count;
    }

    /** 작성일·ID 내림차순(API v2 M-8). {@code idx_post_member_id_created_at_id}를 역순으로 읽는다. */
    public List<Long> postIds(long memberId, int limit, long offset) {
        return jdbc.queryForList(
                "SELECT p.id FROM post p WHERE p.member_id = :id AND p.deleted_at IS NULL"
                        + " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit OFFSET :offset",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("limit", limit)
                        .addValue("offset", offset),
                Long.class);
    }

    // ---------------------------------------------------------------- 좋아요한 글(M-9)

    /** 회원이 좋아요한 글 중 삭제되지 않은 글 수. 작성자가 탈퇴했어도 글이 남아 있으면 센다. */
    public long countLikedPosts(long memberId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM post_like l JOIN post p ON p.id = l.post_id AND p.deleted_at IS NULL"
                        + " WHERE l.member_id = :id",
                new MapSqlParameterSource("id", memberId),
                Long.class);
        return count == null ? 0 : count;
    }

    /**
     * 좋아요한 글을 게시글 작성일·ID 내림차순으로 읽는다(API v2: M-8/M-9 모두 게시글 작성일과 ID 내림차순). 좋아요 시각 순서가 아니다. (post_id, member_id)
     * 유일 키 때문에 같은 글이 두 번 나오지 않는다.
     */
    public List<Long> likedPostIds(long memberId, int limit, long offset) {
        return jdbc.queryForList(
                "SELECT p.id FROM post_like l JOIN post p ON p.id = l.post_id AND p.deleted_at IS NULL"
                        + " WHERE l.member_id = :id ORDER BY p.created_at DESC, p.id DESC LIMIT :limit OFFSET :offset",
                new MapSqlParameterSource()
                        .addValue("id", memberId)
                        .addValue("limit", limit)
                        .addValue("offset", offset),
                Long.class);
    }
}
