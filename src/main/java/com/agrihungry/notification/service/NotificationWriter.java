package com.agrihungry.notification.service;

import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.NewNotification;
import com.agrihungry.notification.stream.NotificationsStored;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원천 이벤트(팔로우·게시글·댓글)를 쓴 트랜잭션 안에서 알림을 저장한다(W35).
 *
 * <ul>
 *   <li>{@link Propagation#MANDATORY}: 호출한 쓰기 트랜잭션에 참여한다. 원천 쓰기가 롤백되면 알림도 함께 롤백되고, 알림 저장이 실패하면 원천 쓰기도 롤백된다.
 *       트랜잭션 밖에서 부르면 {@code IllegalTransactionStateException}이다.
 *   <li>자기 자신에게는 알리지 않는다. 수신자는 쓰는 시점의 활성 회원이다.
 *   <li>같은 수신자·같은 원천은 한 건이다. 댓글에서 게시글 작성자를 언급하면 COMMENT 대신 MENTION 한 건만 저장한다(15 D15 가안).
 * </ul>
 *
 * 저장한 수신자는 {@link NotificationsStored}로 알린다. 실시간 신호(N-5 SSE)는 커밋 뒤에만 나가며 전달 실패는 쓰기에 영향이 없다.
 */
@Component
@RequiredArgsConstructor
public class NotificationWriter {

    private final NotificationMapper notifications;
    private final ApplicationEventPublisher events;

    /** M-12 팔로우 성공. 두 회원은 호출자가 이미 활성으로 잠가 확인했다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void followed(long followerId, long targetId, long followId, LocalDateTime now) {
        if (followerId == targetId) {
            return;
        }
        store(List.of(new NewNotification(targetId, followerId, NotificationType.FOLLOW, followId, null, null)), now);
    }

    /** P-4 게시글 작성. 작성자를 팔로우하는 활성 회원 모두에게 한 건씩. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void postCreated(long authorId, long postId, LocalDateTime now) {
        List<NewNotification> batch = new ArrayList<>();
        for (long follower : notifications.activeFollowerIds(authorId)) {
            if (follower != authorId) {
                batch.add(
                        new NewNotification(follower, authorId, NotificationType.FOLLOWING_POST, postId, postId, null));
            }
        }
        store(batch, now);
    }

    /**
     * R-2 댓글 작성. 언급 회원(활성 확인·중복 제거는 호출자가 했다)에게 MENTION, 게시글 작성자에게 COMMENT. 작성자가 언급되었으면 MENTION 한 건이다.
     *
     * @param mentionMemberIds 중복 제거된 활성 언급 회원(요청 순서)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void commentCreated(
            long commenterId, long postId, long commentId, List<Long> mentionMemberIds, LocalDateTime now) {
        Map<Long, NotificationType> recipients = new LinkedHashMap<>();
        for (long mentioned : mentionMemberIds) {
            if (mentioned != commenterId) {
                recipients.putIfAbsent(mentioned, NotificationType.MENTION);
            }
        }
        notifications
                .activePostAuthorId(postId)
                .filter(author -> author != commenterId)
                .ifPresent(author -> recipients.putIfAbsent(author, NotificationType.COMMENT));
        List<NewNotification> batch = recipients.entrySet().stream()
                .map(e -> new NewNotification(e.getKey(), commenterId, e.getValue(), commentId, postId, commentId))
                .toList();
        store(batch, now);
    }

    /**
     * R-4 댓글 수정. 이번 수정으로 새로 추가된 언급 회원에게만 MENTION을 저장한다. 수정자 자신, 글 작성자, 이 댓글로 이미 알림을 받은 회원은 제외한다.
     *
     * <p>같은 댓글·같은 수신자는 {@code uk_notification_source_recipient}로 한 건뿐이다. 그래서 언급을 뺐다가 다시 넣어도(기존 알림이 남아 있으므로) 새 알림을 만들지
     * 않는다. 건너뛰지 않고 INSERT하면 유일 키 위반으로 수정 전체가 롤백된다. 빠진 언급의 기존 알림은 건드리지 않는다.
     *
     * @param addedMentionIds 이전 언급에 없던, 활성 확인이 끝난 회원(요청 순서)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void commentEdited(
            long editorId, long postId, long commentId, List<Long> addedMentionIds, LocalDateTime now) {
        if (addedMentionIds.isEmpty()) {
            return;
        }
        Set<Long> skip = new HashSet<>(notifications.commentNotificationRecipientIds(commentId));
        skip.add(editorId);
        notifications.activePostAuthorId(postId).ifPresent(skip::add);
        List<NewNotification> batch = addedMentionIds.stream()
                .filter(skip::add)
                .map(id -> new NewNotification(id, editorId, NotificationType.MENTION, commentId, postId, commentId))
                .toList();
        store(batch, now);
    }

    private void store(List<NewNotification> batch, LocalDateTime now) {
        notifications.insertAll(batch, now);
        if (!batch.isEmpty()) {
            events.publishEvent(new NotificationsStored(
                    batch.stream().map(NewNotification::recipientId).toList()));
        }
    }
}
