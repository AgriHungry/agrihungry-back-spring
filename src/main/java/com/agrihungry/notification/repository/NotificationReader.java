package com.agrihungry.notification.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.RawNotificationRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * actor의 이미지 URL이 필요한 알림 목록·단건 조회. SQL은 {@link NotificationMapper}에 있고 여기서는 원본 열 행을 계약의 행으로 바꾸기만 한다(URL 계산에
 * 스프링 빈 {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2.1). SQL이나 조건 로직을 더하지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class NotificationReader {

    private final NotificationMapper notifications;
    private final ProfileImageUrls profileImages;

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

    /** 인자와 결과 규칙은 {@link NotificationMapper#selectOwned}와 같다. */
    public Optional<NotificationRow> findOwned(long recipientId, long notificationId) {
        return notifications.selectOwned(recipientId, notificationId).map(this::row);
    }

    /** 인자와 정렬은 {@link NotificationMapper#selectPage}와 같다. */
    public List<NotificationRow> page(long recipientId, LocalDateTime afterCreatedAt, Long afterId, int limit) {
        return notifications.selectPage(recipientId, afterCreatedAt, afterId, limit).stream()
                .map(this::row)
                .toList();
    }

    private NotificationRow row(RawNotificationRow raw) {
        return new NotificationRow(
                raw.id(),
                NotificationType.valueOf(raw.type()),
                raw.actorId(),
                raw.actorStatus(),
                raw.actorNickname(),
                profileImages.read(raw.actorId(), raw.actorProfileImageKey(), raw.actorProfileImageUrl()),
                raw.postId(),
                raw.commentId(),
                raw.postLive(),
                raw.commentLive(),
                raw.readAt(),
                raw.createdAt());
    }
}
