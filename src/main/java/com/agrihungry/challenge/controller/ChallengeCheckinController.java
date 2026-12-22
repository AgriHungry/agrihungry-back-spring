package com.agrihungry.challenge.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.challenge.domain.ChallengeInputPolicy;
import com.agrihungry.challenge.domain.CheckinPatchCommand;
import com.agrihungry.challenge.dto.ChallengeResponses.Checkin;
import com.agrihungry.challenge.dto.ChallengeResponses.CheckinList;
import com.agrihungry.challenge.service.ChallengeCheckinService;
import com.agrihungry.challenge.service.ChallengeCheckinService.Photo;
import com.agrihungry.image.ImageResponses;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 챌린지 인증 API(CH-8~CH-11, 35 API 명세 6-2). 모두 본인 API다: 다른 회원의 인증을 돌려주는 API는 없고, 메모·사진은 여기서만 내려간다. 응답은 {@code private, no-store}다.
 *
 * <ul>
 *   <li>CH-8 {@code GET .../checkins} 내 인증 전체, 날짜 내림차순.
 *   <li>CH-9 {@code POST .../checkins} multipart {@code memo?, image?}(둘 다 없어도 됨) → 201 + {@code Location}. 날짜는 서버의 오늘(KST)이다.
 *   <li>CH-10 {@code PATCH .../checkins/{id}} multipart {@code memo?, image?, removeImage?}. memo를 보내지 않으면 유지, 빈 값이면 삭제한다.
 *   <li>CH-11 {@code DELETE .../checkins/{id}} → 204.
 *   <li>{@code GET .../checkins/{id}/image}: 본인 인증 사진 바이트(Bearer 필요). 응답의 {@code imageUrl}이 가리키는 경로다. 비공개 저장소의 객체는 공개 URL로 노출하지 않는다.
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/challenges/{challengeId}/checkins")
@RequiredArgsConstructor
public class ChallengeCheckinController {

    private final ChallengeCheckinService checkins;

    /** CH-8. */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<CheckinList> list(
            @PathVariable long challengeId, @AuthenticationPrincipal AuthenticatedMember member) {
        return ChallengeController.noStore(ResponseEntity.ok()).body(checkins.list(member.memberId(), challengeId));
    }

    /** CH-9. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Checkin> create(
            @PathVariable long challengeId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestParam(required = false) String memo,
            @RequestPart(name = "image", required = false) MultipartFile image) {
        String parsedMemo = ChallengeInputPolicy.checkinMemo(memo);
        Checkin created =
                checkins.create(member.memberId(), challengeId, parsedMemo, MultipartParts.optionalImage(image));
        return ChallengeController.noStore(ResponseEntity.created(
                        URI.create("/api/v1/challenges/" + challengeId + "/checkins/" + created.checkinId())))
                .body(created);
    }

    /** CH-10. */
    @PatchMapping(path = "/{checkinId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Checkin> update(
            @PathVariable long challengeId,
            @PathVariable long checkinId,
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestParam(required = false) String memo,
            @RequestParam(required = false) String removeImage,
            @RequestPart(name = "image", required = false) MultipartFile image) {
        MultipartFile photo = MultipartParts.optionalImage(image);
        CheckinPatchCommand command = ChallengeInputPolicy.checkinPatch(memo, removeImage, photo != null);
        return ChallengeController.noStore(ResponseEntity.ok())
                .body(checkins.update(member.memberId(), challengeId, checkinId, command, photo));
    }

    /** CH-11. */
    @DeleteMapping("/{checkinId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> delete(
            @PathVariable long challengeId,
            @PathVariable long checkinId,
            @AuthenticationPrincipal AuthenticatedMember member) {
        checkins.delete(member.memberId(), challengeId, checkinId);
        return ResponseEntity.noContent().build();
    }

    /** 본인 인증 사진. 서버가 다시 인코딩한 JPEG다. */
    @GetMapping("/{checkinId}/image")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Resource> image(
            @PathVariable long challengeId,
            @PathVariable long checkinId,
            @AuthenticationPrincipal AuthenticatedMember member) {
        Photo photo = checkins.photo(member.memberId(), challengeId, checkinId);
        return ImageResponses.ok("image/jpeg", photo.bytes().length, "checkin-" + checkinId)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(new ByteArrayResource(photo.bytes()));
    }
}
