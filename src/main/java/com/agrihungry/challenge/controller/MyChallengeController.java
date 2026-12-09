package com.agrihungry.challenge.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeSummary;
import com.agrihungry.challenge.service.ChallengeQueryService;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CH-7 {@code GET /members/me/challenges}. 내가 참여한 적 있는(그만둔 것·삭제된 것 포함) 챌린지. 삭제된 챌린지는 {@code deleted=true}, {@code status=ENDED}로 남고
 * {@code my}는 그대로 계산한다.
 */
@RestController
@RequestMapping("/api/v1/members/me/challenges")
@RequiredArgsConstructor
public class MyChallengeController {

    private final ChallengeQueryService queries;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PageResponse<ChallengeSummary>> list(
            @Valid PageParams page, @AuthenticationPrincipal AuthenticatedMember member) {
        return ChallengeController.noStore(ResponseEntity.ok()).body(queries.mine(member.memberId(), page));
    }
}
