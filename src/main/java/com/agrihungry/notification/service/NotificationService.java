package com.agrihungry.notification.service;

import com.agrihungry.global.config.ClockConfig;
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
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.repository.NotificationReader;
import com.agrihungry.notification.repository.NotificationReader.NotificationRow;
import com.agrihungry.notification.stream.NotificationsRead;
import com.agrihungry.post.dto.PostResponses.AuthorSummary;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 본인 알림 조회·읽음(N-1~N-4). 모든 작업은 인증된 회원 본인의 알림만 대상으로 하며, 다른 회원의 알림은 없는 알림과 같은 404 {@code NOTIFICATION_NOT_FOUND}다.
 *
 * <ul>
 *   <li>N-1: {@code createdAt DESC, id DESC} 커서. 커서는 목록 종류 {@code notifications}와 수신자 ID에 묶여 다른 회원·다른 목록의 커서는 400
 *       {@code INVALID_CURSOR}다.
 *   <li>N-3: 반복 요청도 200이며 처음 읽은 시각을 유지한다(API v2 가안, D15 미확정).
 *   <li>N-4: 서버가 이 요청을 처리하기 시작한 기준 시각까지(같은 시각 포함) 생성된 본인 미읽음을 일괄 처리한다(2026-12-04 요청자 결정). 기준 시각은 서버 시계로만 정하고
 *       클라이언트 값을 받지 않는다.
 *   <li>삭제된 게시글·댓글의 알림도 목록과 미읽음 수에 그대로 포함한다(2026-12-04 요청자 결정). 게시글이 삭제되면 {@code target}은 {@code null}이고 그 아래
 *       댓글·언급 알림도 같다. 댓글만 삭제되면 글 target에 {@code commentDeleted:true}(2026-12-17 결정). 대상이 살아 있으면 기존 target을 그대로 둔다.
 *   <li>탈퇴 actor는 탈퇴 회원 공개 표시 규칙으로 가린다(D15·D25 미확정 가안). 보관 기간 정리는 {@link com.agrihungry.notification.retention.NotificationRetention}(개발·테스트 전용)이다.
 * </ul>
 *
 * N-3·N-4가 미읽음을 실제로 바꾸면 {@link NotificationsRead}로 알려 본인의 다른 연결(N-5)이 다시 조회하게 한다.
 */
@Service
@RequiredArgsConstructor
public class NotificationService {

    static final String LIST_TYPE = "notifications";
    static final String WITHDRAWN_NICKNAME = "탈퇴한 회원";

    /** MySQL {@code DATETIME} 범위. 이 밖의 커서는 위조로 보고 거부한다. */
    private static final LocalDateTime MIN_DATETIME = LocalDateTime.of(1000, 1, 1, 0, 0);

    private static final LocalDateTime MAX_DATETIME = LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000);

    private final NotificationMapper notifications;
    private final NotificationReader reader;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    public CursorResponse<NotificationResponse> list(long memberId, CursorParams params) {
        String scope = Long.toString(memberId);
        Cursor cursor = CursorCodec.decode(params.cursor(), LIST_TYPE, scope);
        LocalDateTime after = cursor == null ? null : toKst(cursor);
        int size = params.size();
        List<NotificationRow> fetched = reader.page(memberId, after, cursor == null ? null : cursor.id(), size + 1);
        return CursorResponse.of(fetched, size, LIST_TYPE, scope, NotificationService::cursorOf)
                .map(NotificationService::toResponse);
    }

    @Transactional(readOnly = true)
    public long unreadCount(long memberId) {
        return notifications.countUnread(memberId);
    }

    @Transactional
    public NotificationResponse markRead(long memberId, long notificationId) {
        if (notifications.markRead(memberId, notificationId, now()) > 0) {
            events.publishEvent(new NotificationsRead(memberId));
        }
        return reader.findOwned(memberId, notificationId)
                .map(NotificationService::toResponse)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOTIFICATION_NOT_FOUND));
    }

    /**
     * N-4. 기준 시각을 DB 연결을 얻기 전에 먼저 잡는다. 트랜잭션을 열지 않는 이유: {@code @Transactional}이면 연결 풀에서 연결을 얻은 뒤에 이 메서드 본문이
     * 실행되므로, 연결 대기 중에 생성된 알림까지 읽음 처리될 수 있다. UPDATE 한 문장은 자동 커밋으로도 원자적이다.
     */
    public void markAllRead(long memberId) {
        LocalDateTime asOf = now();
        if (notifications.markAllRead(memberId, asOf) > 0) {
            events.publishEvent(new NotificationsRead(memberId));
        }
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
        return new NotificationResponse(
                row.id(),
                row.type(),
                actor,
                target(row, actorId),
                message(row, actor.nickname()),
                row.readAt() != null,
                kst(row.createdAt()));
    }

    /**
     * 종류별 target. 삭제된 게시글로 이동할 수 없도록 글이 삭제됐으면 {@code null}이다(2026-12-04 요청자 결정). 댓글·언급은 글이 삭제되면(글 하위 접근은 404이므로)
     * {@code null}, 글이 살아 있고 댓글만 삭제됐으면 글로 이동하되 댓글 id 없이 {@code commentDeleted:true}를 내린다(2026-12-17 결정). FOLLOW는 게시글·댓글 대상이 아니므로 이 결정과 무관하며 탈퇴 actor면 {@code memberId:null}(기존 가안)이다.
     */
    static Target target(NotificationRow row, Long actorId) {
        return switch (row.type()) {
            case FOLLOW -> new MemberTarget(actorId);
            case FOLLOWING_POST -> row.postLive() ? new PostTarget(row.postId()) : null;
            case COMMENT, MENTION ->
                !row.postLive()
                        ? null
                        : row.commentLive()
                                ? CommentTarget.live(row.postId(), row.commentId())
                                : CommentTarget.commentDeleted(row.postId());
        };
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
        return new Cursor(row.createdAt().atZone(ClockConfig.KST).toInstant(), row.id());
    }

    /** 커서의 시각을 저장 형식(KST DATETIME(6))으로 되돌린다. 마이크로초 단위가 아니거나 DATETIME 범위 밖이면 위조된 커서다(팔로우 목록과 같은 규칙). */
    private static LocalDateTime toKst(Cursor cursor) {
        if (cursor.createdAt().getNano() % 1_000 != 0) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        LocalDateTime at;
        try {
            at = LocalDateTime.ofInstant(cursor.createdAt(), ClockConfig.KST);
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
                value.atZone(ClockConfig.KST).toOffsetDateTime());
    }
}
