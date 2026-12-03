package com.agrihungry.notification.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.global.response.CursorParams;
import com.agrihungry.global.response.CursorResponse;
import com.agrihungry.notification.dto.NotificationResponse;
import com.agrihungry.notification.dto.NotificationResponse.UnreadCount;
import com.agrihungry.notification.service.NotificationService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사용자 알림 API(N-1~N-4, 35 API 명세 v2 §6). 모두 본인 인증 필수이며 응답이 회원별이므로 공용 캐시를 금지한다. N-5(SSE)는 {@link NotificationStreamController}다.
 */
@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class NotificationController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final NotificationService notifications;

    /** N-1. */
    @GetMapping
    public ResponseEntity<CursorResponse<NotificationResponse>> list(
            @Valid CursorParams params, @AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(notifications.list(member.memberId(), params));
    }

    /** N-2. */
    @GetMapping("/unread-count")
    public ResponseEntity<UnreadCount> unreadCount(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(new UnreadCount(notifications.unreadCount(member.memberId())));
    }

    /** N-3. 본문은 {@code {"read": true}}만 허용한다(읽지 않음으로 되돌리기는 명세에 없다). */
    @PatchMapping("/{notificationId}")
    public ResponseEntity<NotificationResponse> markRead(
            @PathVariable long notificationId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        requireReadTrue(body);
        return noStore(ResponseEntity.ok()).body(notifications.markRead(member.memberId(), notificationId));
    }

    /** N-4. */
    @PostMapping("/read-all")
    public ResponseEntity<Void> markAllRead(@AuthenticationPrincipal AuthenticatedMember member) {
        notifications.markAllRead(member.memberId());
        return ResponseEntity.noContent().build();
    }

    public static void requireReadTrue(Map<String, Object> body) {
        Object read = body == null ? null : body.get("read");
        if (!Boolean.TRUE.equals(read)) {
            String message = read instanceof Boolean ? "read는 true만 허용됩니다." : "read는 필수이며 true여야 합니다.";
            throw new InvalidRequestException(List.of(new FieldErrorDetail("read", message)));
        }
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
