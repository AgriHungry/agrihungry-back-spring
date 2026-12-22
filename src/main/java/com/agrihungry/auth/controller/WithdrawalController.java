package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.WithdrawalRequest;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.WithdrawalService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** M-6 회원 탈퇴. 성공은 본문 없는 204 + refresh 쿠키 삭제다. 오류 응답은 쿠키를 건드리지 않는다. 탈퇴 대상은 인증된 본인뿐이다. */
@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class WithdrawalController {

    private final WithdrawalService withdrawals;
    private final RefreshCookieFactory cookies;
    private final ClientIpResolver ipResolver;

    @PostMapping(value = "/me/withdrawal", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> withdraw(
            @AuthenticationPrincipal AuthenticatedMember member,
            @Valid @RequestBody WithdrawalRequest request,
            HttpServletRequest http) {
        if (request.password() != null) {
            withdrawals.withdrawWithPassword(member, request.password(), ipResolver.resolve(http));
        } else {
            withdrawals.withdrawWithReauthToken(member, request.reauthToken());
        }
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
