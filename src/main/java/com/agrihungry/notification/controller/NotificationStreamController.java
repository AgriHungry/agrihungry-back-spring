package com.agrihungry.notification.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.config.ConditionalOnServiceInstance;
import com.agrihungry.notification.stream.NotificationStreams;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * N-5 알림 변경 신호 스트림. 인증은 다른 API와 같은 {@code Authorization: Bearer}만 받는다(쿼리 파라미터 자격 증명 없음). 계약은
 * {@code docs/db/notification.md} §8.
 */
@ConditionalOnServiceInstance
@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class NotificationStreamController {

    /** nginx 계열 프록시의 응답 버퍼링을 끈다. Caddy는 {@code text/event-stream}을 자동으로 바로 흘려보낸다. */
    private static final String NO_BUFFERING = "X-Accel-Buffering";

    private final NotificationStreams streams;

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@AuthenticationPrincipal AuthenticatedMember member) {
        SseEmitter emitter = streams.open(member);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .header(NO_BUFFERING, "no")
                .body(emitter);
    }
}
