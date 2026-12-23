package com.agrihungry.notification.mapper;

import com.agrihungry.notification.domain.NotificationType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 알림 SQL(W35, N-1~N-4). 스키마는 {@code V202612011500__create_notification.sql}(엔티티 없음). SQL은
 * {@code mapper/notification/NotificationMapper.xml}.
 *
 * <p>쓰기({@link #insertAll})는 원천 이벤트(팔로우·게시글·댓글)를 쓴 서비스 트랜잭션 안에서만 호출한다. 수신자 조회({@link #activeFollowerIds},
 * {@link #activePostAuthorId})는 잠금 없는 스냅샷 읽기다(설계 이유는 {@code docs/db/notification.md} §4).
 *
 * <p>목록·단건 조회는 actor의 이미지 URL을 만드는 데 스프링 빈이 필요해 {@link com.agrihungry.notification.repository.NotificationReader}가 부른다
 * (docs/db/mybatis.md 2.1).
 */
@Mapper
public interface NotificationMapper {

    /** 저장할 알림 한 건. {@code postId}·{@code commentId}는 종류에 따라 null이다. */
    record NewNotification(
            long recipientId, long actorId, NotificationType type, long sourceId, Long postId, Long commentId) {}

    /** 목록·단건 조회의 원본 열. {@code NotificationReader} 밖에서 쓰지 않는다. */
    record RawNotificationRow(
            long id,
            String type,
            long actorId,
            String actorStatus,
            String actorNickname,
            String actorProfileImageUrl,
            String actorProfileImageKey,
            Long postId,
            Long commentId,
            boolean postLive,
            boolean commentLive,
            LocalDateTime readAt,
            LocalDateTime createdAt) {}

    // ---------------------------------------------------------------- 수신자

    /** 작성자를 팔로우하는 활성 회원 ID(FOLLOWING_POST 수신자). ID 오름차순, 잠금 없음. */
    List<Long> activeFollowerIds(@Param("memberId") long memberId);

    /** 게시글 작성자가 활성 회원이면 그 ID(COMMENT 수신자). 잠금 없음. */
    Optional<Long> activePostAuthorId(@Param("postId") long postId);

    /**
     * 이 댓글을 원천으로 이미 알림(COMMENT·MENTION)을 받은 회원 ID. {@code uk_notification_source_recipient}가 같은 댓글·수신자 조합을 한 건으로 제한하므로,
     * 수정(R-4)이 새 언급 알림을 넣기 전에 걸러내는 데 쓴다. 호출자가 댓글 행을 잠근 트랜잭션 안에서 부른다.
     */
    List<Long> commentNotificationRecipientIds(@Param("commentId") long commentId);

    // ---------------------------------------------------------------- 쓰기

    /** {@link #insertAll}의 문장 하나에 담는 최대 행 수. */
    int INSERT_CHUNK = 500;

    /** {@link #insertRows}의 한 행. {@code sourceType}은 getter가 아닌 메서드에서 나와 따로 넘긴다. */
    record InsertRow(NewNotification notification, String sourceType) {}

    /**
     * 입력 순서대로 {@value #INSERT_CHUNK}행씩 여러 행 INSERT 한 문장으로 넣는다(docs/db/mybatis.md 11.4). 같은 수신자·원천이 이미 있으면 유일 키가
     * {@link org.springframework.dao.DuplicateKeyException}을 던지고 호출한 트랜잭션 전체가 롤백된다(조용히 무시하지 않는다). 원자성은 호출자의
     * 트랜잭션이 준다. 빈 목록이면 아무것도 하지 않는다.
     */
    default void insertAll(Collection<NewNotification> notifications, LocalDateTime now) {
        List<InsertRow> rows = notifications.stream()
                .map(notification ->
                        new InsertRow(notification, notification.type().sourceType()))
                .toList();
        for (int from = 0; from < rows.size(); from += INSERT_CHUNK) {
            insertRows(rows.subList(from, Math.min(from + INSERT_CHUNK, rows.size())), now);
        }
    }

    /** {@link #insertAll} 전용. {@code rows}는 비어 있지 않아야 한다. 직접 부르지 않는다. */
    void insertRows(@Param("rows") List<InsertRow> rows, @Param("now") LocalDateTime now);

    /**
     * 본인 알림 한 건을 읽음으로 바꾼다. 이미 읽었으면 바꾸지 않는다(첫 읽음 시각 유지). 시계가 생성 시각보다 이르면 생성 시각으로 맞춘다.
     *
     * @return 바뀐 행 수(0 또는 1). 0이어도 이미 읽은 본인 알림일 수 있다
     */
    int markRead(
            @Param("recipientId") long recipientId,
            @Param("notificationId") long notificationId,
            @Param("now") LocalDateTime now);

    /**
     * 기준 시각 {@code asOf}까지(같은 시각 포함) 생성된 본인 미읽음 알림을 모두 읽음으로 바꾼다(N-4, 2026-12-04 요청자 결정). {@code asOf}보다 늦게 생성된 알림은
     * 그대로 미읽음이다. 문장 하나라 그 자체로 원자적이다. 읽음 시각은 {@code asOf}이며 대상 행은 모두 {@code created_at <= asOf}라 {@code
     * ck_notification_read_at}을 지킨다.
     *
     * @return 바뀐 행 수
     */
    int markAllRead(@Param("recipientId") long recipientId, @Param("asOf") LocalDateTime asOf);

    // ---------------------------------------------------------------- 보관 기간 정리(개발·테스트 전용)

    /**
     * {@code cutoff}보다 먼저(같은 시각 제외) 생성된 알림 ID를 오래된 순으로 최대 {@code limit}개. 잠금 없는 스냅샷 읽기이며 {@code
     * idx_notification_created_at_id}만 읽는다(커버링).
     */
    List<Long> expiredIds(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /**
     * 주어진 ID 중 아직 {@code cutoff}보다 오래된 행만 지운다. 기본 키로만 찾으므로 잠그는 행이 이 묶음으로 한정되고, 조건을 다시 확인하므로 후보를 읽은 뒤 바뀐 행(다른 실행이 이미 지운
     * 행 등)은 건너뛴다. 알림을 참조하는 테이블은 없다. 빈 목록이면 쿼리 없이 0이다.
     *
     * @return 실제로 지운 행 수
     */
    default int deleteExpired(Collection<Long> ids, LocalDateTime cutoff) {
        if (ids.isEmpty()) {
            return 0;
        }
        return deleteExpiredRows(ids, cutoff);
    }

    /** {@link #deleteExpired} 전용. {@code ids}는 비어 있지 않아야 한다. 직접 부르지 않는다. */
    int deleteExpiredRows(@Param("ids") Collection<Long> ids, @Param("cutoff") LocalDateTime cutoff);

    // ---------------------------------------------------------------- 조회

    long countUnread(@Param("recipientId") long recipientId);

    /** {@code NotificationReader} 전용. 본인 알림 한 건. 다른 회원의 알림이면 비어 있다(미존재와 구분하지 않는다). */
    Optional<RawNotificationRow> selectOwned(
            @Param("recipientId") long recipientId, @Param("notificationId") long notificationId);

    /**
     * {@code NotificationReader} 전용. {@code createdAt DESC, id DESC}로 최대 {@code limit}행.
     *
     * @param afterCreatedAt 커서 위치. 이 위치({@code afterCreatedAt}, {@code afterId})보다 뒤(더 오래된) 행부터 읽는다. {@code null}이면 첫 페이지
     */
    List<RawNotificationRow> selectPage(
            @Param("recipientId") long recipientId,
            @Param("afterCreatedAt") LocalDateTime afterCreatedAt,
            @Param("afterId") Long afterId,
            @Param("limit") int limit);
}
