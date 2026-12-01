package com.agrihungry.post.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.post.dto.LikeResult;
import com.agrihungry.post.service.PostLikeService;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 게시글 좋아요 API(P-7·P-8). 인증 필수이며 본문이 없다. P-7의 {@code Location}은 35 API 명세 v2대로 {@code /api/v1/posts/{postId}/likes}다(회원
 * ID를 붙이지 않는다).
 */
@RestController
@RequestMapping("/api/v1/posts/{postId}/likes")
@RequiredArgsConstructor
public class PostLikeController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final PostLikeService likes;

    /** P-7. 201, {@code {postId, isLiked: true, likeCount}}. */
    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<LikeResult> like(
            @PathVariable long postId, @AuthenticationPrincipal AuthenticatedMember member) {
        LikeResult result = likes.like(member.memberId(), postId);
        URI location = URI.create("/api/v1/posts/" + postId + "/likes");
        return ResponseEntity.created(location)
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(result);
    }

    /** P-8. 204. */
    @DeleteMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> unlike(@PathVariable long postId, @AuthenticationPrincipal AuthenticatedMember member) {
        likes.unlike(member.memberId(), postId);
        return ResponseEntity.noContent().build();
    }
}
