package com.agrihungry.post.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.global.idempotency.IdempotencyKeys;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.PostFilter;
import com.agrihungry.post.domain.PostSort;
import com.agrihungry.post.domain.Viewer;
import com.agrihungry.post.dto.PostResponses.PostDetail;
import com.agrihungry.post.dto.PostResponses.PostSummary;
import com.agrihungry.post.service.PostCommandService;
import com.agrihungry.post.service.PostQueryService;
import com.agrihungry.post.view.GuestViewCookie;
import com.agrihungry.post.view.PostViewService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 커뮤니티 게시글 API(P-1·P-2·P-4·P-5·P-6). 목록은 공개이며 Authorization 헤더를 읽지 않는다. 상세는 선택 인증이다: 헤더가 없으면 비회원, 헤더가 있는데 인증에 실패하면 W08의 기록된 사유
 * (401 {@code AUTH_UNAUTHORIZED}·{@code AUTH_TOKEN_EXPIRED}, 503 {@code AUTH_STATE_UNAVAILABLE})로 응답한다. 상세·쓰기 응답은 사용자별이므로 공개 캐시를 금지한다.
 *
 * <p>상세는 W19 일별 조회 기록({@link PostViewService})을 먼저 남긴다. 비회원은 {@link GuestViewCookie}로 식별하며 쿠키가 없으면 성공 응답에 발급한다.
 */
@RestController
@RequestMapping("/api/v1/posts")
@RequiredArgsConstructor
public class PostController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final PostQueryService queries;
    private final PostCommandService commands;
    private final PostViewService views;
    private final GuestViewCookie guestCookie;

    @GetMapping
    public PageResponse<PostSummary> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Long itemId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sort,
            @Valid PageParams page) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        PostCategory parsedCategory = null;
        if (category != null && !category.isEmpty()) {
            parsedCategory = PostCategory.parse(category).orElse(null);
            if (parsedCategory == null) {
                errors.add(new FieldErrorDetail("category", "category는 FREE, PEST, CROP 중 하나여야 합니다."));
            }
        }
        if (itemId != null && itemId <= 0) {
            errors.add(new FieldErrorDetail("itemId", "itemId는 양의 정수여야 합니다."));
        }
        PostSort parsedSort = PostSort.CREATED_AT;
        if (sort != null) {
            parsedSort = PostSort.parse(sort).orElse(null);
            if (parsedSort == null) {
                errors.add(new FieldErrorDetail(
                        "sort", "sort는 createdAt,desc · viewCount,desc · likeCount,desc 중 하나여야 합니다."));
            }
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return queries.list(
                new PostFilter(parsedCategory, itemId, PostRequestParser.keyword(keyword)), parsedSort, page);
    }

    @GetMapping("/{postId}")
    public ResponseEntity<PostDetail> detail(
            @PathVariable long postId,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        if (member == null && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            // 필터가 기록한 실패 사유(401/503)를 AuthExceptionAdvice가 AuthFailures.from으로 응답한다.
            throw new AccessDeniedException("authorization header was supplied but not accepted");
        }
        // 일별 조회 기록(W19) 후 상세를 읽어 응답 viewCount에 이번 조회가 포함되게 한다. 비회원 쿠키는 상세가 성공했을 때만 발급한다.
        String issuedGuestId = null;
        if (member != null) {
            views.recordMemberView(postId, member.memberId());
        } else {
            String guestId = guestCookie.read(request).orElse(null);
            if (guestId == null) {
                guestId = guestCookie.newId();
                issuedGuestId = guestId;
            }
            views.recordGuestView(postId, guestId);
        }
        PostDetail detail = queries.detail(postId, viewer(member));
        ResponseEntity.BodyBuilder response = noStore(ResponseEntity.ok());
        if (issuedGuestId != null) {
            response.header(
                    HttpHeaders.SET_COOKIE, guestCookie.issue(issuedGuestId).toString());
        }
        return response.body(detail);
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PostDetail> create(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body,
            @RequestHeader(name = IdempotencyKeys.HEADER, required = false) String idempotencyKey) {
        PostCreateCommand command = PostRequestParser.create(body);
        String key = IdempotencyKeys.parse(idempotencyKey);
        PostDetail created =
                IdempotencyKeys.retryOnDuplicate(key, () -> commands.create(member.memberId(), command, key));
        return noStore(ResponseEntity.created(URI.create("/api/v1/posts/" + created.postId())))
                .body(created);
    }

    @PatchMapping("/{postId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PostDetail> update(
            @PathVariable long postId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        return noStore(ResponseEntity.ok())
                .body(commands.update(member.memberId(), postId, PostRequestParser.patch(body)));
    }

    @DeleteMapping("/{postId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> delete(@PathVariable long postId, @AuthenticationPrincipal AuthenticatedMember member) {
        commands.delete(member.memberId(), postId);
        return ResponseEntity.noContent().build();
    }

    private static Viewer viewer(AuthenticatedMember member) {
        return member == null ? null : new Viewer(member.memberId(), member.role());
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
