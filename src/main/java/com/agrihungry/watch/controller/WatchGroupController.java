package com.agrihungry.watch.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupDetail;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupList;
import com.agrihungry.watch.dto.WatchResponses.WatchItem;
import com.agrihungry.watch.service.WatchGroupCommandService;
import com.agrihungry.watch.service.WatchGroupQueryService;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 출하 전 시세 지켜보기 API(WG-1~WG-8, 계약 {@code docs/watch/shipment-watch-contract.md}, SCRUM-118). 모든 경로가 회원 전용이며(비로그인 401
 * {@code AUTH_UNAUTHORIZED}) 다른 회원의 그룹·항목은 404로 숨긴다. 가격 조회 기능({@code app.price.read-api.enabled})이 꺼져 있어도 CRUD는 동작하고, 항목 추가만 503
 * {@code PRICE_API_UNAVAILABLE}이다. 응답은 회원별이므로 공개 캐시를 금지한다(챌린지 API와 같은 {@code private, no-store}).
 */
@RestController
@RequestMapping("/api/v1/watch-groups")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class WatchGroupController {

    private static final String PRIVATE_NO_STORE = "private, no-store";
    private static final String BASE = "/api/v1/watch-groups/";

    private final WatchGroupQueryService queries;
    private final WatchGroupCommandService commands;
    private final Clock clock;

    /** WG-1. */
    @GetMapping
    public ResponseEntity<WatchGroupList> list(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(queries.list(member.memberId()));
    }

    /** WG-2. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WatchGroupDetail> create(
            @AuthenticationPrincipal AuthenticatedMember member, @RequestBody Map<String, Object> body) {
        WatchGroupDetail created = commands.create(member.memberId(), WatchRequestParser.create(body, today()));
        return noStore(ResponseEntity.created(URI.create(BASE + created.groupId())))
                .body(created);
    }

    /** WG-3. */
    @GetMapping("/{groupId}")
    public ResponseEntity<WatchGroupDetail> detail(
            @PathVariable long groupId, @AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(queries.detail(member.memberId(), groupId));
    }

    /** WG-4. */
    @PatchMapping(path = "/{groupId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WatchGroupDetail> rename(
            @PathVariable long groupId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        return noStore(ResponseEntity.ok())
                .body(commands.rename(member.memberId(), groupId, WatchRequestParser.rename(body)));
    }

    /** WG-5. */
    @DeleteMapping("/{groupId}")
    public ResponseEntity<Void> delete(
            @PathVariable long groupId, @AuthenticationPrincipal AuthenticatedMember member) {
        commands.delete(member.memberId(), groupId);
        return noContent();
    }

    /** WG-6. */
    @PostMapping(path = "/{groupId}/items", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WatchItem> addItem(
            @PathVariable long groupId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        WatchItem created = commands.addItem(member.memberId(), groupId, WatchRequestParser.item(body, today()));
        return noStore(ResponseEntity.created(URI.create(BASE + groupId + "/items/" + created.watchItemId())))
                .body(created);
    }

    /** WG-7. */
    @PatchMapping(path = "/{groupId}/items/{watchItemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WatchItem> updateItem(
            @PathVariable long groupId,
            @PathVariable long watchItemId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        return noStore(ResponseEntity.ok())
                .body(commands.updateItem(
                        member.memberId(), groupId, watchItemId, WatchRequestParser.patch(body, today())));
    }

    /** WG-8. */
    @DeleteMapping("/{groupId}/items/{watchItemId}")
    public ResponseEntity<Void> removeItem(
            @PathVariable long groupId,
            @PathVariable long watchItemId,
            @AuthenticationPrincipal AuthenticatedMember member) {
        commands.removeItem(member.memberId(), groupId, watchItemId);
        return noContent();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ClockConfig.KST));
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }

    /** 204도 같은 캐시 헤더를 붙인다. */
    private static ResponseEntity<Void> noContent() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .build();
    }
}
