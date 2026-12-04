package com.agrihungry.notification.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.notification.domain.NotificationType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

/**
 * 알림 SQL(W35, N-1~N-4). 스키마는 {@code V202612011500__create_notification.sql}. 엔티티 없이 JDBC로 접근하고 값은 모두 이름 있는 파라미터로 바인딩한다.
 *
 * <p>쓰기({@link #insertAll})는 원천 이벤트(팔로우·게시글·댓글)를 쓴 서비스 트랜잭션 안에서만 호출한다. 수신자 조회({@link #activeFollowerIds},
 * {@link #activePostAuthorId})는 잠금 없는 스냅샷 읽기다(설계 이유는 {@code docs/db/notification.md} §4).
 */
@Repository
@RequiredArgsConstructor
public class NotificationJdbcRepository {

    private static final String ACTIVE = "ACTIVE";

    private final NamedParameterJdbcTemplate jdbc;
    private final ProfileImageUrls profileImages;

    /** 저장할 알림 한 건. {@code postId}·{@code commentId}는 종류에 따라 null이다. */
    public record NewNotification(
            long recipientId, long actorId, NotificationType type, long sourceId, Long postId, Long commentId) {}

    /**
     * 목록·단건 조회 행. actor 회원 상태를 함께 읽어 탈퇴 표시를 판단하고, 대상 게시글·댓글의 삭제 여부를 함께 읽어 {@code target:null}을 판단한다(2026-12-04
     * 요청자 결정, 15 D15).
     *
     * @param postLive {@code post_id}의 게시글이 있고 삭제되지 않았으면 true. FOLLOW(게시글 없음)는 false이며 쓰지 않는다
     * @param commentLive {@code comment_id}의 댓글이 있고 삭제되지 않았으면 true. 댓글이 없는 종류는 false이며 쓰지 않는다
     */
    public record NotificationRow(
            long id,
            NotificationType type,
            long actorId,
            String actorStatus,
            String actorNickname,
            String actorProfileImageUrl,
            Long postId,
            Long commentId,
            boolean postLive,
            boolean commentLive,
            LocalDateTime readAt,
            LocalDateTime createdAt) {}

    // ---------------------------------------------------------------- 수신자

    /** 작성자를 팔로우하는 활성 회원 ID(FOLLOWING_POST 수신자). 잠금 없음. */
    public List<Long> activeFollowerIds(long memberId) {
        return jdbc.queryForList(
                "SELECT f.follower_id FROM follow f JOIN member m ON m.id = f.follower_id AND m.status = :active"
                        + " WHERE f.following_id = :id ORDER BY f.follower_id",
                new MapSqlParameterSource().addValue("id", memberId).addValue("active", ACTIVE),
                Long.class);
    }

    /** 게시글 작성자가 활성 회원이면 그 ID(COMMENT 수신자). 잠금 없음. */
    public Optional<Long> activePostAuthorId(long postId) {
        List<Long> rows = jdbc.queryForList(
                "SELECT p.member_id FROM post p JOIN member m ON m.id = p.member_id AND m.status = :active"
                        + " WHERE p.id = :id",
                new MapSqlParameterSource().addValue("id", postId).addValue("active", ACTIVE),
                Long.class);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    // ---------------------------------------------------------------- 쓰기

    /**
     * 한 번에 넣는다. 같은 수신자·원천이 이미 있으면 유일 키가 {@link org.springframework.dao.DuplicateKeyException}을 던지고 호출한 트랜잭션 전체가
     * 롤백된다(조용히 무시하지 않는다).
     */
    public void insertAll(Collection<NewNotification> notifications, LocalDateTime now) {
        if (notifications.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = notifications.stream()
                .map(n -> new MapSqlParameterSource()
                        .addValue("recipient", n.recipientId())
                        .addValue("actor", n.actorId())
                        .addValue("type", n.type().name())
                        .addValue("sourceType", n.type().sourceType())
                        .addValue("sourceId", n.sourceId())
                        .addValue("postId", n.postId(), Types.BIGINT)
                        .addValue("commentId", n.commentId(), Types.BIGINT)
                        .addValue("now", now))
                .toArray(SqlParameterSource[]::new);
        jdbc.batchUpdate(
                "INSERT INTO notification (recipient_id, actor_id, type, source_type, source_id, post_id, comment_id,"
                        + " created_at, updated_at)"
                        + " VALUES (:recipient, :actor, :type, :sourceType, :sourceId, :postId, :commentId, :now, :now)",
                batch);
    }

    /**
     * 본인 알림 한 건을 읽음으로 바꾼다. 이미 읽었으면 바꾸지 않는다(첫 읽음 시각 유지). 시계가 생성 시각보다 이르면 생성 시각으로 맞춘다.
     *
     * @return 바뀐 행 수(0 또는 1). 0이어도 이미 읽은 본인 알림일 수 있다
     */
    public int markRead(long recipientId, long notificationId, LocalDateTime now) {
        return jdbc.update(
                "UPDATE notification SET read_at = GREATEST(:now, created_at), updated_at = :now"
                        + " WHERE id = :id AND recipient_id = :recipient AND read_at IS NULL",
                new MapSqlParameterSource()
                        .addValue("id", notificationId)
                        .addValue("recipient", recipientId)
                        .addValue("now", now));
    }

    /**
     * 기준 시각 {@code asOf}까지(같은 시각 포함) 생성된 본인 미읽음 알림을 모두 읽음으로 바꾼다(N-4, 2026-12-04 요청자 결정). {@code asOf}보다 늦게 생성된 알림은
     * 그대로 미읽음이다. 문장 하나라 그 자체로 원자적이다. 읽음 시각은 {@code asOf}이며 대상 행은 모두 {@code created_at <= asOf}라 {@code
     * ck_notification_read_at}을 지킨다.
     */
    public int markAllRead(long recipientId, LocalDateTime asOf) {
        return jdbc.update(
                "UPDATE notification SET read_at = :asOf, updated_at = :asOf"
                        + " WHERE recipient_id = :recipient AND read_at IS NULL AND created_at <= :asOf",
                new MapSqlParameterSource().addValue("recipient", recipientId).addValue("asOf", asOf));
    }

    // ---------------------------------------------------------------- 보관 기간 정리(개발·테스트 전용)

    /**
     * {@code cutoff}보다 먼저(같은 시각 제외) 생성된 알림 ID를 오래된 순으로 최대 {@code limit}개. 잠금 없는 스냅샷 읽기이며 {@code
     * idx_notification_created_at_id}만 읽는다(커버링).
     */
    public List<Long> expiredIds(LocalDateTime cutoff, int limit) {
        return jdbc.queryForList(
                expiredIdsSql(),
                new MapSqlParameterSource().addValue("cutoff", cutoff).addValue("limit", limit),
                Long.class);
    }

    /** 정리 후보 SQL. 실행 계획 회귀 테스트가 같은 문장을 {@code EXPLAIN}하도록 공개한다. */
    public static String expiredIdsSql() {
        return "SELECT id FROM notification FORCE INDEX (idx_notification_created_at_id)"
                + " WHERE created_at < :cutoff ORDER BY created_at, id LIMIT :limit";
    }

    /**
     * 주어진 ID 중 아직 {@code cutoff}보다 오래된 행만 지운다. 기본 키로만 찾으므로 잠그는 행이 이 묶음으로 한정되고, 조건을 다시 확인하므로 후보를 읽은 뒤 바뀐 행(다른 실행이 이미 지운
     * 행 등)은 건너뛴다. 알림을 참조하는 테이블은 없다.
     *
     * @return 실제로 지운 행 수
     */
    public int deleteExpired(Collection<Long> ids, LocalDateTime cutoff) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.update(
                "DELETE FROM notification WHERE id IN (:ids) AND created_at < :cutoff",
                new MapSqlParameterSource().addValue("ids", ids).addValue("cutoff", cutoff));
    }

    // ---------------------------------------------------------------- 조회

    public long countUnread(long recipientId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE recipient_id = :recipient AND read_at IS NULL",
                new MapSqlParameterSource("recipient", recipientId),
                Long.class);
        return count == null ? 0 : count;
    }

    /** 본인 알림 한 건. 다른 회원의 알림이면 비어 있다(미존재와 구분하지 않는다). */
    public Optional<NotificationRow> findOwned(long recipientId, long notificationId) {
        List<NotificationRow> rows = jdbc.query(
                SELECT + " WHERE n.id = :id AND n.recipient_id = :recipient",
                new MapSqlParameterSource().addValue("id", notificationId).addValue("recipient", recipientId),
                this::row);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * {@code createdAt DESC, id DESC}로 최대 {@code limit}행.
     *
     * @param afterCreatedAt 커서 위치. 이 위치({@code afterCreatedAt}, {@code afterId})보다 뒤(더 오래된) 행부터 읽는다. {@code null}이면 첫 페이지
     */
    public List<NotificationRow> page(long recipientId, LocalDateTime afterCreatedAt, Long afterId, int limit) {
        MapSqlParameterSource params =
                new MapSqlParameterSource().addValue("recipient", recipientId).addValue("limit", limit);
        if (afterCreatedAt != null) {
            params.addValue("afterCreatedAt", afterCreatedAt).addValue("afterId", afterId);
        }
        return jdbc.query(pageSql(afterCreatedAt != null), params, this::row);
    }

    /** 목록 SQL. 실행 계획 회귀 테스트가 같은 문장을 {@code EXPLAIN}하도록 공개한다. */
    public static String pageSql(boolean hasCursor) {
        StringBuilder sql = new StringBuilder(SELECT).append(" WHERE n.recipient_id = :recipient");
        if (hasCursor) {
            // (created_at, id) < (:afterCreatedAt, :afterId). 앞의 created_at <= 조건이 인덱스 범위가 되도록 펼쳐 쓴다.
            sql.append(" AND n.created_at <= :afterCreatedAt")
                    .append(" AND (n.created_at < :afterCreatedAt OR n.id < :afterId)");
        }
        return sql.append(" ORDER BY n.created_at DESC, n.id DESC LIMIT :limit").toString();
    }

    // notification 인덱스를 역순으로 읽다가 LIMIT에서 멈추도록 조인 순서를 고정하고 actor는 PK로만 찾는다. 회원 수가 적으면 옵티마이저가
    // member 해시 조인을 골라 임시 테이블·filesort가 생기는 것을 실제 MySQL 8.4 EXPLAIN에서 확인했다.
    // 대상 게시글·댓글도 같은 문장에서 PK로 한 행씩만 찾는다(페이지당 쿼리 하나, 행마다 추가 조회 없음). 목록과 단건(N-3) 응답이 같은 문장을 써서 target 판단이
    // 어긋나지 않는다. 게시글·댓글은 soft delete라 행이 남고 FK가 있으므로 LEFT JOIN이 비는 경우는 없지만, 비면 삭제된 것과 같이 본다.
    private static final String SELECT =
            "SELECT n.id, n.type, n.actor_id, m.status, m.nickname, m.profile_image_url, m.profile_image_key,"
                    + " n.post_id, n.comment_id, n.read_at, n.created_at,"
                    + " (p.id IS NOT NULL AND p.deleted_at IS NULL) AS post_live,"
                    + " (c.id IS NOT NULL AND c.deleted_at IS NULL) AS comment_live"
                    + " FROM notification n STRAIGHT_JOIN member m FORCE INDEX (PRIMARY) ON m.id = n.actor_id"
                    + " LEFT JOIN post p FORCE INDEX (PRIMARY) ON p.id = n.post_id"
                    + " LEFT JOIN comment c FORCE INDEX (PRIMARY) ON c.id = n.comment_id";

    private NotificationRow row(ResultSet rs, int rowNum) throws SQLException {
        return new NotificationRow(
                rs.getLong("id"),
                NotificationType.valueOf(rs.getString("type")),
                rs.getLong("actor_id"),
                rs.getString("status"),
                rs.getString("nickname"),
                profileImages.read(
                        rs.getLong("actor_id"), rs.getString("profile_image_key"), rs.getString("profile_image_url")),
                rs.getObject("post_id", Long.class),
                rs.getObject("comment_id", Long.class),
                rs.getBoolean("post_live"),
                rs.getBoolean("comment_live"),
                rs.getObject("read_at", LocalDateTime.class),
                rs.getObject("created_at", LocalDateTime.class));
    }
}
