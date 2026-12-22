package com.agrihungry.member.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.member.dto.ProfileResponses.MyProfile;
import com.agrihungry.member.dto.ProfileResponses.ProfileImage;
import com.agrihungry.member.dto.ProfileResponses.PublicProfile;
import com.agrihungry.member.service.ProfileImageService;
import com.agrihungry.member.service.ProfileService;
import com.agrihungry.post.dto.PostResponses.PostSummary;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 프로필 API(M-1~M-4·M-7~M-9, 35 API 명세 v2 §2).
 *
 * <ul>
 *   <li>M-1~M-4·M-9는 본인 전용({@code @PreAuthorize("isAuthenticated()")}). 경로의 {@code me}가 {@code {memberId}}보다 먼저 매칭된다.
 *   <li>M-7은 선택 인증이다. 헤더가 없으면 게스트({@code isMe}·{@code isFollowing} false), 헤더가 있는데 인증에 실패하면 공통 인증 오류다(P-2·M-10과 같은 판정).
 *   <li>M-8은 공개이며 P-1처럼 Authorization 헤더를 읽지 않는다.
 * </ul>
 *
 * 본인·조회자별 응답은 공용 캐시를 금지한다.
 */
@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class ProfileController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final ProfileService profiles;
    private final ProfileImageService profileImages;

    /** M-1. */
    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MyProfile> me(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(profiles.myProfile(member.memberId()));
    }

    /** M-2. 생략한 값은 유지한다. */
    @PatchMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MyProfile> update(
            @AuthenticationPrincipal AuthenticatedMember member, @RequestBody Map<String, Object> body) {
        return noStore(ResponseEntity.ok()).body(profiles.update(member.memberId(), ProfileRequestParser.patch(body)));
    }

    /**
     * M-3. multipart {@code file} 한 장으로 교체한다. 400 {@code INVALID_IMAGE}, 413 {@code IMAGE_TOO_LARGE}, 503 {@code
     * IMAGE_STORAGE_UNAVAILABLE}.
     */
    @PutMapping(path = "/me/profile-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ProfileImage> replaceProfileImage(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestPart(name = "file", required = false) MultipartFile file) {
        return noStore(ResponseEntity.ok()).body(new ProfileImage(profileImages.replace(member.memberId(), file)));
    }

    /** M-4. 이미지가 없어도 204다. */
    @DeleteMapping("/me/profile-image")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> deleteProfileImage(@AuthenticationPrincipal AuthenticatedMember member) {
        profileImages.detach(member.memberId());
        return ResponseEntity.status(HttpStatus.NO_CONTENT)
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .build();
    }

    /** M-9. 본인 전용. 권한 검사는 {@code LikedPostsAccessPolicy}로 분리해 이후 공개 경로가 재사용할 수 있게 한다. */
    @GetMapping("/me/liked-posts")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PageResponse<PostSummary>> likedPosts(
            @AuthenticationPrincipal AuthenticatedMember member, @Valid PageParams page) {
        return noStore(ResponseEntity.ok()).body(profiles.likedPosts(member.memberId(), member.memberId(), page));
    }

    /** M-7. */
    @GetMapping("/{memberId}")
    public ResponseEntity<PublicProfile> publicProfile(
            @PathVariable long memberId,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        if (member == null && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            // 필터가 기록한 실패 사유(401/503)를 AuthExceptionAdvice가 응답한다.
            throw new AccessDeniedException("authorization header was supplied but not accepted");
        }
        return noStore(ResponseEntity.ok())
                .body(profiles.publicProfile(memberId, member == null ? null : member.memberId()));
    }

    /** M-8. */
    @GetMapping("/{memberId}/posts")
    public PageResponse<PostSummary> memberPosts(@PathVariable long memberId, @Valid PageParams page) {
        return profiles.memberPosts(memberId, page);
    }

    private static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
