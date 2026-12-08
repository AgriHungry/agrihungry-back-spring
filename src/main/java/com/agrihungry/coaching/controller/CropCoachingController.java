package com.agrihungry.coaching.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.coaching.dto.CropCoachingResponse;
import com.agrihungry.coaching.service.CropCoachingService;
import com.agrihungry.global.exception.InvalidRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * AI-2 사진 출하 준비 코칭(SCRUM-107). 회원 전용. multipart 하나의 경로가 두 단계를 받는다: {@code image}(사진 단계) 또는 {@code confirmToken}+{@code crop}(확인 단계).
 * 계약은 {@code docs/ai/crop-coaching-api.md}.
 */
@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class CropCoachingController {

    private final CropCoachingService coaching;

    @PostMapping(path = "/crop-coaching", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CropCoachingResponse> coach(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestParam(name = "image", required = false) MultipartFile image,
            @RequestParam(name = "regionCode", required = false) String regionCode,
            @RequestParam(name = "confirmToken", required = false) String confirmToken,
            @RequestParam(name = "crop", required = false) String crop) {
        CropCoachingResponse response;
        if (confirmToken != null) {
            if (image != null) {
                throw new InvalidRequestException("image", "확인 단계에는 사진을 함께 보낼 수 없습니다.");
            }
            response = coaching.coachConfirmed(member.memberId(), confirmToken, crop, regionCode);
        } else {
            // 토큰 없는 작물 이름만의 코칭은 받지 않는다(하루 횟수 없는 글 코칭이 되지 않게).
            if (crop != null) {
                throw new InvalidRequestException("crop", "crop은 confirmToken과 함께 보내야 합니다.");
            }
            response = coaching.coachPhoto(member.memberId(), image, regionCode);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(response);
    }
}
