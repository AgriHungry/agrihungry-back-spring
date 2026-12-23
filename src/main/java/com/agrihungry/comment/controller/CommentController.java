package com.agrihungry.comment.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.comment.controller.CommentRequestParser.CreateComment;
import com.agrihungry.comment.dto.CommentResponse;
import com.agrihungry.comment.service.CommentService;
import com.agrihungry.global.idempotency.IdempotencyKeys;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.post.domain.Viewer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * 댓글 API(R-1·R-2·R-3·R-4, 35 API 명세 v2 §4). 목록은 선택 인증이다: 헤더가 없으면 비회원, 헤더가 있는데 인증에 실패하면 W08의 기록된 사유(401·503)로 응답한다(P-2와 같은
 * 방식). 응답의 {@code isMine}·{@code canDelete}·{@code canEdit}가 사용자별이므로 공개 캐시를 금지한다.
 */
@RestController
@RequestMapping("/api/v1/posts/{postId}/comments")
@RequiredArgsConstructor
public class CommentController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final CommentService comments;

    @GetMapping
    public ResponseEntity<PageResponse<CommentResponse>> list(
            @PathVariable long postId,
            @Valid PageParams page,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        if (member == null && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            // 필터가 기록한 실패 사유(401/503)를 AuthExceptionAdvice가 AuthFailures.from으로 응답한다.
            throw new AccessDeniedException("authorization header was supplied but not accepted");
        }
        Viewer viewer = member == null ? null : new Viewer(member.memberId(), member.role());
        return noStore(ResponseEntity.ok()).body(comments.list(postId, viewer, page));
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<CommentResponse> create(
            @PathVariable long postId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body,
            @RequestHeader(name = IdempotencyKeys.HEADER, required = false) String idempotencyKey) {
        CreateComment command = CommentRequestParser.create(body);
        String key = IdempotencyKeys.parse(idempotencyKey);
        CommentResponse created = IdempotencyKeys.retryOnDuplicate(
                key,
                () -> comments.create(member.memberId(), postId, command.content(), command.mentionMemberIds(), key));
        return noStore(ResponseEntity.created(
                        URI.create("/api/v1/posts/" + postId + "/comments/" + created.commentId())))
                .body(created);
    }

    /** R-4. 본문 규칙은 R-2와 같아 {@link CommentRequestParser#create}를 그대로 쓴다. 작성자 본인만 수정할 수 있다(ADMIN도 불가). */
    @PatchMapping("/{commentId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<CommentResponse> update(
            @PathVariable long postId,
            @PathVariable long commentId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body) {
        CreateComment command = CommentRequestParser.create(body);
        return noStore(ResponseEntity.ok())
                .body(comments.update(
                        member.memberId(), postId, commentId, command.content(), command.mentionMemberIds()));
    }

    @DeleteMapping("/{commentId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> delete(
            @PathVariable long postId,
            @PathVariable long commentId,
            @AuthenticationPrincipal AuthenticatedMember member) {
        comments.delete(member.memberId(), postId, commentId);
        return ResponseEntity.noContent().build();
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
