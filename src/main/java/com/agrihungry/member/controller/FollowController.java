package com.agrihungry.member.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.response.CursorParams;
import com.agrihungry.global.response.CursorResponse;
import com.agrihungry.member.dto.FollowResponses.FollowResult;
import com.agrihungry.member.dto.FollowResponses.MemberListItem;
import com.agrihungry.member.service.FollowService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 팔로우 API(M-10~M-13, 35 API 명세 v2 §2).
 *
 * <ul>
 *   <li>M-10 팔로잉·M-11 팔로워 목록은 <b>선택 인증</b>이다. {@code Authorization} 헤더가 없으면 게스트({@code isFollowing}·{@code isMe}는 false),
 *       헤더가 있는데 인증에 실패하면 W08이 기록한 공통 인증 오류(401 {@code AUTH_UNAUTHORIZED}·{@code AUTH_TOKEN_EXPIRED}, 503
 *       {@code AUTH_STATE_UNAVAILABLE})다. 판정 방식은 P-2({@code PostController#detail})와 같다.
 *   <li>M-12 팔로우·M-13 해제는 인증 필수({@code @PreAuthorize("isAuthenticated()")})이며 본문이 없다.
 * </ul>
 *
 * 응답이 조회자별이므로 목록과 쓰기 응답은 공용 캐시를 금지한다.
 */
@RestController
@RequestMapping("/api/v1/members/{memberId}")
@RequiredArgsConstructor
public class FollowController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final FollowService follows;

    /** M-10. 팔로잉 커서는 API v2의 팔로잉 탭 적용 가안(15 D14 세부 조건 미정)이다. */
    @GetMapping("/followings")
    public ResponseEntity<CursorResponse<MemberListItem>> followings(
            @PathVariable long memberId,
            @Valid CursorParams params,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        requireAcceptedCredentials(member, request);
        return noStore(ResponseEntity.ok()).body(follows.followings(memberId, viewerId(member), params));
    }

    /** M-11. */
    @GetMapping("/followers")
    public ResponseEntity<CursorResponse<MemberListItem>> followers(
            @PathVariable long memberId,
            @Valid CursorParams params,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        requireAcceptedCredentials(member, request);
        return noStore(ResponseEntity.ok()).body(follows.followers(memberId, viewerId(member), params));
    }

    /** M-12. {@code Location}은 명세대로 생성된 관계 {@code /api/v1/members/{targetId}/followers/{viewerId}}를 가리킨다. */
    @PostMapping("/followers")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<FollowResult> follow(
            @PathVariable long memberId, @AuthenticationPrincipal AuthenticatedMember member) {
        FollowResult result = follows.follow(member.memberId(), memberId);
        URI location = URI.create("/api/v1/members/" + memberId + "/followers/" + member.memberId());
        return noStore(ResponseEntity.created(location)).body(result);
    }

    /** M-13. */
    @DeleteMapping("/followers")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> unfollow(
            @PathVariable long memberId, @AuthenticationPrincipal AuthenticatedMember member) {
        follows.unfollow(member.memberId(), memberId);
        return ResponseEntity.noContent().build();
    }

    /** 선택 인증: 헤더를 보냈는데 인증되지 않았으면 필터가 기록한 사유로 응답한다(AuthExceptionAdvice). */
    private static void requireAcceptedCredentials(AuthenticatedMember member, HttpServletRequest request) {
        if (member == null && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            throw new AccessDeniedException("authorization header was supplied but not accepted");
        }
    }

    private static Long viewerId(AuthenticatedMember member) {
        return member == null ? null : member.memberId();
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
