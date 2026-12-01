package com.agrihungry.notification.service;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import com.agrihungry.global.response.CursorParams;
import com.agrihungry.global.response.CursorResponse;
import com.agrihungry.notification.dto.NotificationResponse;
import com.agrihungry.notification.dto.NotificationResponse.CommentTarget;
import com.agrihungry.notification.dto.NotificationResponse.MemberTarget;
import com.agrihungry.notification.dto.NotificationResponse.PostTarget;
import com.agrihungry.notification.dto.NotificationResponse.Target;
import com.agrihungry.notification.repository.NotificationJdbcRepository;
import com.agrihungry.notification.repository.NotificationJdbcRepository.NotificationRow;
import com.agrihungry.post.dto.PostResponses.AuthorSummary;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 본인 알림 조회·읽음(N-1~N-4). 모든 작업은 인증된 회원 본인의 알림만 대상으로 하며, 다른 회원의 알림은 없는 알림과 같은 404 {@code NOTIFICATION_NOT_FOUND}다.
 *
 * <ul>
 *   <li>N-1: {@code createdAt DESC, id DESC} 커서. 커서는 목록 종류 {@code notifications}와 수신자 ID에 묶여 다른 회원·다른 목록의 커서는 400
 *       {@code INVALID_CURSOR}다.
 *   <li>N-3: 반복 요청도 200이며 처음 읽은 시각을 유지한다(API v2 가안).
 *   <li>N-4: 처리 시각까지 생성된 미읽음을 일괄 처리한다(API v2 가안, 15 D15 미확정).
 *   <li>삭제된 대상·탈퇴 actor의 알림도 목록과 미읽음 수에 그대로 포함한다. actor는 탈퇴 회원 공개 표시 규칙으로 가린다. 숨김·{@code target:null}·보관 기간은 15 D15
 *       확정 전이라 적용하지 않는다.
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class NotificationService {

    static final String LIST_TYPE = "notifications";
    static final String WITHDRAWN_NICKNAME = "탈퇴한 회원";

    /** MySQL {@code DATETIME} 범위. 이 밖의 커서는 위조로 보고 거부한다. */
    private static final LocalDateTime MIN_DATETIME = LocalDateTime.of(1000, 1, 1, 0, 0);

    private static final LocalDateTime MAX_DATETIME = LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000);

    private final NotificationJdbcRepository notifications;
    private final Clock clock;

    @Transactional(readOnly = true)
    public CursorResponse<NotificationResponse> list(long memberId, CursorParams params) {
        String scope = Long.toString(memberId);
        Cursor cursor = CursorCodec.decode(params.cursor(), LIST_TYPE, scope);
        LocalDateTime after = cursor == null ? null : toKst(cursor);
        int size = params.size();
        List<NotificationRow> fetched =
                notifications.page(memberId, after, cursor == null ? null : cursor.id(), size + 1);
        return CursorResponse.of(fetched, size, LIST_TYPE, scope, NotificationService::cursorOf)
                .map(NotificationService::toResponse);
    }

    @Transactional(readOnly = true)
    public long unreadCount(long memberId) {
        return notifications.countUnread(memberId);
    }

    @Transactional
    public NotificationResponse markRead(long memberId, long notificationId) {
        notifications.markRead(memberId, notificationId, now());
        return notifications
                .findOwned(memberId, notificationId)
                .map(NotificationService::toResponse)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOTIFICATION_NOT_FOUND));
    }

    @Transactional
    public void markAllRead(long memberId) {
        notifications.markAllRead(memberId, now());
    }

    // ---------------------------------------------------------------- 변환

    public static NotificationResponse toResponse(NotificationRow row) {
        boolean withdrawn = !"ACTIVE".equals(row.actorStatus());
        Long actorId = withdrawn ? null : row.actorId();
        AuthorSummary actor = new AuthorSummary(
                actorId,
                withdrawn ? WITHDRAWN_NICKNAME : row.actorNickname(),
                withdrawn ? null : row.actorProfileImageUrl(),
                withdrawn);
        Target target = switch (row.type()) {
            case FOLLOW -> new MemberTarget(actorId);
            case FOLLOWING_POST -> new PostTarget(row.postId());
            case COMMENT, MENTION -> new CommentTarget(row.postId(), row.commentId());
        };
        return new NotificationResponse(
                row.id(),
                row.type(),
                actor,
                target,
                message(row, actor.nickname()),
                row.readAt() != null,
                kst(row.createdAt()));
    }

    /** 표시 문구 가안. 닉네임은 조회 시점 값을 쓴다(닉네임 변경·탈퇴가 바로 반영된다). */
    private static String message(NotificationRow row, String nickname) {
        return switch (row.type()) {
            case FOLLOW -> nickname + "님이 회원님을 팔로우했어요.";
            case FOLLOWING_POST -> nickname + "님이 새 게시글을 작성했어요.";
            case COMMENT -> nickname + "님이 회원님의 게시글에 댓글을 남겼어요.";
            case MENTION -> nickname + "님이 댓글에서 회원님을 언급했어요.";
        };
    }

    // ---------------------------------------------------------------- 커서·시각

    private static Cursor cursorOf(NotificationRow row) {
        return new Cursor(row.createdAt().atZone(JpaAuditingConfig.KST).toInstant(), row.id());
    }

    /** 커서의 시각을 저장 형식(KST DATETIME(6))으로 되돌린다. 마이크로초 단위가 아니거나 DATETIME 범위 밖이면 위조된 커서다(팔로우 목록과 같은 규칙). */
    private static LocalDateTime toKst(Cursor cursor) {
        if (cursor.createdAt().getNano() % 1_000 != 0) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        LocalDateTime at;
        try {
            at = LocalDateTime.ofInstant(cursor.createdAt(), JpaAuditingConfig.KST);
        } catch (DateTimeException e) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        if (at.isBefore(MIN_DATETIME) || at.isAfter(MAX_DATETIME)) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        return at;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static String kst(LocalDateTime value) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                value.atZone(JpaAuditingConfig.KST).toOffsetDateTime());
    }
}
