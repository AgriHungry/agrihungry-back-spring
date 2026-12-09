package com.agrihungry.challenge.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.challenge.domain.ChallengeCreateCommand;
import com.agrihungry.challenge.domain.ChallengeInputPolicy;
import com.agrihungry.challenge.domain.ChallengeStatus;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeDetail;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeSummary;
import com.agrihungry.challenge.service.ChallengeCommandService;
import com.agrihungry.challenge.service.ChallengeParticipationService;
import com.agrihungry.challenge.service.ChallengeQueryService;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.post.domain.Viewer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 챌린지 API(CH-1~CH-6, 35 API 명세 6-2). 관리자 기반 영농 인증 챌린지다: 관리자가 등록·삭제하고 회원은 참여한 뒤 진행 중인 날에 하루 1회 인증한다(인증은
 * {@link ChallengeCheckinController}).
 *
 * <ul>
 *   <li>CH-1 {@code POST /challenges} 관리자. multipart {@code title, description, startDate, endDate, goalCount, image?(, type?)} → 201 + {@code Location}.
 *       일반 회원은 403 {@code AUTH_FORBIDDEN}, 비로그인은 공통 인증 오류. 수정 API는 없다.
 *   <li>CH-2·CH-3 선택 인증. 헤더가 없으면 게스트({@code my=null}), 헤더가 있는데 인증에 실패하면 기록된 사유(401·503)로 응답한다.
 *   <li>CH-4 {@code DELETE /challenges/{id}} 관리자 soft delete → 204.
 *   <li>CH-5 {@code PUT /challenges/{id}/participation} 회원, 본문 없음. 이미 참여 중이면 그대로 200. CH-6 {@code DELETE} → 204.
 * </ul>
 *
 * 응답은 사용자별이므로 공개 캐시를 금지한다.
 */
@RestController
@RequestMapping("/api/v1/challenges")
@RequiredArgsConstructor
public class ChallengeController {

    private static final String PRIVATE_NO_STORE = "private, no-store";

    private final ChallengeQueryService queries;
    private final ChallengeCommandService commands;
    private final ChallengeParticipationService participations;
    private final Clock clock;

    /** CH-1. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ChallengeDetail> create(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String title,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String goalCount,
            @RequestPart(name = "image", required = false) MultipartFile image) {
        ChallengeCreateCommand command = ChallengeInputPolicy.create(
                type, title, description, startDate, endDate, goalCount, LocalDate.now(clock));
        ChallengeDetail created = commands.create(viewer(member), command, MultipartParts.optionalImage(image));
        return noStore(ResponseEntity.created(URI.create("/api/v1/challenges/" + created.challengeId())))
                .body(created);
    }

    /** CH-2. */
    @GetMapping
    public ResponseEntity<PageResponse<ChallengeSummary>> list(
            @RequestParam(required = false) String status,
            @Valid PageParams page,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        ChallengeStatus parsed = null;
        if (status != null && !status.isEmpty()) {
            parsed = ChallengeStatus.parse(status).orElse(null);
            if (parsed == null) {
                throw new InvalidRequestException(
                        List.of(new FieldErrorDetail("status", "status는 UPCOMING, ONGOING, ENDED 중 하나여야 합니다.")));
            }
        }
        rejectBadCredentials(member, request);
        return noStore(ResponseEntity.ok()).body(queries.list(parsed, page, viewer(member)));
    }

    /** CH-3. */
    @GetMapping("/{challengeId}")
    public ResponseEntity<ChallengeDetail> detail(
            @PathVariable long challengeId,
            @AuthenticationPrincipal AuthenticatedMember member,
            HttpServletRequest request) {
        rejectBadCredentials(member, request);
        return noStore(ResponseEntity.ok()).body(queries.detail(challengeId, viewer(member)));
    }

    /** CH-4. */
    @DeleteMapping("/{challengeId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable long challengeId) {
        commands.delete(challengeId);
        return ResponseEntity.noContent().build();
    }

    /** CH-5. 이미 참여 중이어도 200과 현재 상태다. */
    @PutMapping("/{challengeId}/participation")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ChallengeDetail> join(
            @PathVariable long challengeId, @AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(ResponseEntity.ok()).body(participations.join(viewer(member), challengeId));
    }

    /** CH-6. */
    @DeleteMapping("/{challengeId}/participation")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> quit(
            @PathVariable long challengeId, @AuthenticationPrincipal AuthenticatedMember member) {
        participations.quit(member.memberId(), challengeId);
        return ResponseEntity.noContent().build();
    }

    static Viewer viewer(AuthenticatedMember member) {
        return member == null ? null : new Viewer(member.memberId(), member.role());
    }

    /** 선택 인증: Authorization 헤더가 있는데 인증에 실패했으면 필터가 기록한 사유(401·503)로 응답하게 한다. */
    static void rejectBadCredentials(AuthenticatedMember member, HttpServletRequest request) {
        if (member == null && request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            throw new AccessDeniedException("authorization header was supplied but not accepted");
        }
    }

    static <B extends ResponseEntity.HeadersBuilder<B>> B noStore(B builder) {
        return builder.header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
