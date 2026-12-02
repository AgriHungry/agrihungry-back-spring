package com.agrihungry.post.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.post.dto.PostResponses.UploadedImage;
import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import com.agrihungry.post.service.PostImageService;
import com.agrihungry.post.service.PostImageService.ImageContent;
import com.agrihungry.post.service.PostImageService.Uploaded;
import java.net.URI;
import java.time.format.DateTimeFormatter;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MultipartFile;

/**
 * 게시글 이미지 API(P-3·P-9 + 읽기 경로, W18 SCRUM-32, D11).
 *
 * <ul>
 *   <li>P-3 {@code POST /post-images} multipart {@code file} → 201 {@code {imageId,url,expiresAt}} + {@code Location}(= {@code url}).
 *   <li>P-9 {@code DELETE /post-images/{imageId}} → 204. 업로더 본인의 첨부 전 이미지만. 404 {@code IMAGE_NOT_FOUND}, 409 {@code IMAGE_ALREADY_ATTACHED}.
 *   <li>{@code GET /post-images/{imageId}/preview}: 업로더 본인의 만료 전 임시 업로드 바이트. Bearer 필요, {@code private, no-store}.
 *   <li>{@code GET /post-images/{imageId}/content}: 살아 있는 게시글에 첨부된 이미지 바이트. 공개, 매 요청 DB 확인({@code no-cache} + ETag 재검증).
 * </ul>
 *
 * 바이트 응답은 DB에 기록한 형식(JPEG·PNG·WebP)만 Content-Type으로 쓰고 {@code nosniff}·{@code sandbox} CSP·inline 파일명을 붙인다.
 */
@RestController
@RequestMapping("/api/v1/post-images")
@RequiredArgsConstructor
public class PostImageController {

    private static final String PRIVATE_NO_STORE = "private, no-store";
    private static final String PUBLIC_REVALIDATE = "public, no-cache";

    private final PostImageService images;

    /** P-3. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<UploadedImage> upload(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestPart(name = "file", required = false) MultipartFile file) {
        Uploaded uploaded = images.upload(member.memberId(), file);
        return ResponseEntity.created(URI.create(uploaded.url()))
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .body(new UploadedImage(
                        uploaded.imageId(),
                        uploaded.url(),
                        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(uploaded.expiresAt()
                                .atZone(JpaAuditingConfig.KST)
                                .toOffsetDateTime())));
    }

    /** P-9. */
    @DeleteMapping("/{imageId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> cancel(
            @AuthenticationPrincipal AuthenticatedMember member, @PathVariable long imageId) {
        images.cancel(member.memberId(), imageId);
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /** 소유자 미리보기. */
    @GetMapping("/{imageId}/preview")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<InputStreamResource> preview(
            @AuthenticationPrincipal AuthenticatedMember member, @PathVariable long imageId) {
        ImageContent content = images.preview(member.memberId(), imageId);
        return bytes(content)
                .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(new InputStreamResource(content.body()));
    }

    /** 첨부 이미지 공개 읽기. 이미지 id의 객체는 바뀌지 않으므로 ETag는 id로 고정이고, 304도 DB 확인을 통과해야만 내린다. */
    @GetMapping("/{imageId}/content")
    public ResponseEntity<InputStreamResource> content(@PathVariable long imageId, WebRequest request) {
        ImageRow row = images.publicImage(imageId);
        String etag = "\"pi-" + row.id() + "\"";
        if (request.checkNotModified(etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(etag)
                    .header(HttpHeaders.CACHE_CONTROL, PUBLIC_REVALIDATE)
                    .build();
        }
        ImageContent content = images.open(row);
        return bytes(content)
                .eTag(etag)
                .header(HttpHeaders.CACHE_CONTROL, PUBLIC_REVALIDATE)
                .body(new InputStreamResource(content.body()));
    }

    private static ResponseEntity.BodyBuilder bytes(ImageContent content) {
        MediaType type = MediaType.parseMediaType(content.contentType());
        return ResponseEntity.ok()
                .contentType(type)
                .contentLength(content.length())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("Cross-Origin-Resource-Policy", "cross-origin")
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                                .filename("image-" + content.imageId() + "." + type.getSubtype())
                                .build()
                                .toString());
    }
}
