package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 팔로우 관계 SQL(M-10~M-13). 스키마는 {@code V202612010935__create_follow.sql}을 그대로 쓴다(엔티티 없음, JDBC).
 *
 * <p>쓰기 트랜잭션은 서비스가 열고, 잠금 조회({@link #lockMemberStatus})는 그 안에서만 호출한다. 목록은 관계 생성 순서
 * {@code created_at DESC, id DESC}의 키셋 페이지이며 각각 {@code idx_follow_following_id_created_at_id}(팔로워)·
 * {@code idx_follow_follower_id_created_at_id}(팔로잉) 인덱스를 범위 조회한다.
 */
@Repository
@RequiredArgsConstructor
public class FollowJdbcRepository {

    private static final String ACTIVE = "ACTIVE";

    private final NamedParameterJdbcTemplate jdbc;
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

    /** 목록 방향. 팔로워 목록은 대상이 {@code following_id}, 상대가 {@code follower_id}다. */
    public enum Direction {
        FOLLOWERS("following_id", "follower_id"),
        FOLLOWINGS("follower_id", "following_id");

        private final String ownerColumn;
        private final String otherColumn;

        Direction(String ownerColumn, String otherColumn) {
            this.ownerColumn = ownerColumn;
            this.otherColumn = otherColumn;
        }
    }

    // ---------------------------------------------------------------- 회원 상태

    /** 활성 회원인지(잠금 없음). 목록의 대상 확인용. */
    public boolean isActive(long memberId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE id = :id AND status = :active",
                        new MapSqlParameterSource().addValue("id", memberId).addValue("active", ACTIVE),
                        Integer.class)
                .isEmpty();
    }

    /**
     * 회원 행을 공유 잠금({@code FOR SHARE})으로 읽어 상태를 돌려준다. 트랜잭션이 끝날 때까지 같은 행의 배타 잠금(탈퇴의 {@code FOR UPDATE}·
     * {@code UPDATE})이 기다린다. 없으면 비어 있다.
     */
    public Optional<String> lockMemberStatus(long memberId) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM member WHERE id = :id FOR SHARE",
                new MapSqlParameterSource("id", memberId),
                String.class);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    // ---------------------------------------------------------------- 쓰기

    /**
     * 관계를 넣는다. 같은 관계가 이미 있으면 유일 키 {@code uk_follow_follower_id_following_id}가
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다(동시 요청 포함).
     *
     * @return 생성된 관계 행 ID(알림 원천, W35)
     */
    public long insert(long followerId, long followingId, LocalDateTime now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at)"
                        + " VALUES (:follower, :following, :now, :now)",
                new MapSqlParameterSource()
                        .addValue("follower", followerId)
                        .addValue("following", followingId)
                        .addValue("now", now),
                keys,
                new String[] {"id"});
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("follow id was not generated");
        }
        return key.longValue();
    }

    /** 탈퇴(M-6): 이 회원이 팔로우하는 관계를 모두 지운다. 반대 방향과 한 문장으로 합치지 않는다(docs/db/follow.md §7.4). */
    public void deleteAllByFollower(long memberId) {
        jdbc.update("DELETE FROM follow WHERE follower_id = :id", new MapSqlParameterSource("id", memberId));
    }

    /** 탈퇴(M-6): 이 회원을 팔로우하는 관계를 모두 지운다. */
    public void deleteAllByFollowing(long memberId) {
        jdbc.update("DELETE FROM follow WHERE following_id = :id", new MapSqlParameterSource("id", memberId));
    }

    /** 관계를 물리 삭제한다(hard delete). 지운 행 수(0 또는 1). */
    public int delete(long followerId, long followingId) {
        return jdbc.update(
                "DELETE FROM follow WHERE follower_id = :follower AND following_id = :following",
                new MapSqlParameterSource().addValue("follower", followerId).addValue("following", followingId));
    }

    // ---------------------------------------------------------------- 집계(D32)

    /** 유효 팔로워 수: 대상을 팔로우하는 활성 회원 관계 수. 팔로워 목록(M-11)에 보이는 회원 수와 같은 기준이다. */
    public long countActiveFollowers(long memberId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow f JOIN member m ON m.id = f.follower_id AND m.status = :active"
                        + " WHERE f.following_id = :id",
                new MapSqlParameterSource().addValue("id", memberId).addValue("active", ACTIVE),
                Long.class);
        return count == null ? 0 : count;
    }

    // ---------------------------------------------------------------- 목록

    /**
     * 한 페이지(최대 {@code limit}행)를 한 번의 쿼리로 읽는다. 상대 회원 중 비활성은 제외하고, 조회자의 팔로우 여부도 같은 쿼리에서 계산한다(행마다 추가 조회 없음).
     *
     * @param afterCreatedAt 커서 위치의 관계 생성 시각. 이 위치({@code afterCreatedAt}, {@code afterId})보다 뒤(더 오래된) 행부터 읽는다.
     *     {@code null}이면 첫 페이지
     * @param viewerId 조회자. 게스트면 {@code null}이며 팔로우 여부는 모두 false다
     */
    public List<MemberRow> page(
            Direction direction, long ownerId, Long viewerId, LocalDateTime afterCreatedAt, Long afterId, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("owner", ownerId)
                .addValue("viewer", viewerId, Types.BIGINT)
                .addValue("active", ACTIVE)
                .addValue("limit", limit);
        if (afterCreatedAt != null) {
            params.addValue("afterCreatedAt", afterCreatedAt).addValue("afterId", afterId);
        }
        return jdbc.query(
                pageSql(direction, afterCreatedAt != null),
                params,
                (rs, i) -> new MemberRow(
                        rs.getLong("follow_id"),
                        rs.getObject("followed_at", LocalDateTime.class),
                        rs.getLong("member_id"),
                        rs.getString("nickname"),
                        rs.getString("bio"),
                        profileImages.read(
                                rs.getLong("member_id"),
                                rs.getString("profile_image_key"),
                                rs.getString("profile_image_url")),
                        rs.getBoolean("viewer_follows")));
    }

    /**
     * 목록 SQL. 이어 붙이는 조각은 {@link Direction}의 컬럼명 상수뿐이다. 실행 계획(인덱스 범위 조회·filesort 없음) 회귀 테스트가 같은 문장을 {@code EXPLAIN}하도록
     * 공개한다.
     */
    public static String pageSql(Direction direction, boolean hasCursor) {
        StringBuilder sql = new StringBuilder()
                .append("SELECT f.id AS follow_id, f.created_at AS followed_at,")
                .append(" m.id AS member_id, m.nickname, m.bio, m.profile_image_url, m.profile_image_key,")
                .append(" EXISTS (SELECT 1 FROM follow v WHERE v.follower_id = :viewer AND v.following_id = m.id)")
                .append(" AS viewer_follows")
                // 관계 인덱스를 역순으로 읽다가 LIMIT에서 멈추도록 follow를 먼저 읽게 고정한다. 작은 표본에서 옵티마이저가 member 전체 스캔을 고르는 것을 막는다.
                .append(" FROM follow f STRAIGHT_JOIN member m ON m.id = f.")
                .append(direction.otherColumn)
                .append(" AND m.status = :active")
                .append(" WHERE f.")
                .append(direction.ownerColumn)
                .append(" = :owner");
        if (hasCursor) {
            // (created_at, id) < (:afterCreatedAt, :afterId). 앞의 created_at <= 조건이 인덱스 범위가 되도록 펼쳐 쓴다.
            sql.append(" AND f.created_at <= :afterCreatedAt")
                    .append(" AND (f.created_at < :afterCreatedAt OR f.id < :afterId)");
        }
        return sql.append(" ORDER BY f.created_at DESC, f.id DESC LIMIT :limit").toString();
    }
}
