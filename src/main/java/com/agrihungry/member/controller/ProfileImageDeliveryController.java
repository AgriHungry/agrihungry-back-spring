package com.agrihungry.member.controller;

import com.agrihungry.image.ImageResponses;
import com.agrihungry.image.PublicImageReader.Opened;
import com.agrihungry.member.service.ProfileImageDeliveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * 활성 회원의 현재 프로필 이미지 공개 읽기(SCRUM-32). 인증이 필요 없고 매 요청 DB로 확인한다({@code no-cache} + ETag 재검증). 클라이언트는 경로를 조립하지 않고 서버가
 * 내린 {@code profileImageUrl}을 그대로 쓴다.
 */
@RestController
@RequiredArgsConstructor
public class ProfileImageDeliveryController {

    private final ProfileImageDeliveryService images;

    @GetMapping("/api/v1/profile-images/{memberId}/{fileName}")
    public ResponseEntity<InputStreamResource> content(
            @PathVariable long memberId, @PathVariable String fileName, WebRequest request) {
        String key = images.publicKey(memberId, fileName);
        // 파일명은 업로드마다 새로 만들어지고 객체는 바뀌지 않으므로 ETag로 쓴다. 304도 위의 DB 확인을 통과해야만 내린다.
        String etag = "\"pf-" + fileName + "\"";
        if (request.checkNotModified(etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(etag)
                    .header(HttpHeaders.CACHE_CONTROL, ImageResponses.PUBLIC_REVALIDATE)
                    .build();
        }
        Opened image = images.open(key);
        return ImageResponses.ok(image.format().contentType(), image.length(), "profile-" + memberId)
                .eTag(etag)
                .header(HttpHeaders.CACHE_CONTROL, ImageResponses.PUBLIC_REVALIDATE)
                .body(new InputStreamResource(image.body()));
    }
}
