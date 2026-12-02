package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.PasswordChangeRequest;
import com.agrihungry.auth.dto.ReauthenticationRequiredResponse;
import com.agrihungry.auth.dto.TokenResponse;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.auth.service.PasswordChangeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M-5 비밀번호 변경. 성공은 A-4·A-5와 같은 200 본문 + refresh 쿠키다. 변경은 확정됐지만 현재 세션을 승격하지 못하면 200 {@code reauthenticationRequired} + 쿠키 삭제다.
 * 오류 응답(400·401·429·503)은 쿠키를 건드리지 않는다. 응답 형태는 개발용 잠정 기본값이다.
 */
@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class PasswordController {

    private final PasswordChangeService passwordChanges;
    private final RefreshCookieFactory cookies;
    private final ClientIpResolver ipResolver;

    @PatchMapping(value = "/me/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Object> changePassword(
            @AuthenticationPrincipal AuthenticatedMember member,
            @Valid @RequestBody PasswordChangeRequest request,
            HttpServletRequest http) {
        Optional<TokenIssue> issue = passwordChanges.change(
                member, request.currentPassword(), request.newPassword(), ipResolver.resolve(http));
        String cookie = issue.map(tokens -> cookies.issue(tokens.refreshToken(), tokens.refreshTtl()))
                .orElseGet(cookies::clear)
                .toString();
        Object body =
                issue.<Object>map(TokenResponse::from).orElseGet(ReauthenticationRequiredResponse::afterPasswordChange);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(body);
    }
}
