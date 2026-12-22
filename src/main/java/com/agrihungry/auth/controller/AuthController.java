package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.LoginRequest;
import com.agrihungry.auth.dto.TokenResponse;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.service.AuthService;
import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.ProblemDetails;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

/**
 * A-4 로그인, A-5 재발급, A-6 로그아웃. 토큰이 담긴 모든 응답은 {@code Cache-Control: no-store}다.
 *
 * <p>A-5·A-6은 쿠키 자격 증명을 쓰므로 {@code CredentialedRequestFilter}가 Origin을 먼저 확인하고, 여기서 {@code application/json}과 빈 객체 {@code {}}를
 * 요구한다(다른 Content-Type은 415, 본문이 비어 있지 않으면 400).
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private static final String BEARER = "bearer ";

    private final AuthService authService;
    private final RefreshCookieFactory cookies;
    private final ClientIpResolver ipResolver;

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        TokenIssue issue = authService.login(request.email(), request.password(), ipResolver.resolve(http));
        return tokens(issue);
    }

    @PostMapping(value = "/refresh", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> refresh(@RequestBody Map<String, Object> body, HttpServletRequest http) {
        requireEmptyObject(body);
        try {
            return tokens(authService.refresh(refreshCookie(http)));
        } catch (BusinessException e) {
            // 쿠키가 더는 쓸 수 없을 때(없음·재사용)만 지운다. 503(저장소 장애·결과 불명)은 쿠키를 건드리지 않는다.
            if (e.getErrorCode() == ErrorCode.AUTH_UNAUTHORIZED || e.getErrorCode() == ErrorCode.AUTH_REFRESH_REUSED) {
                ProblemDetail problem = ProblemDetails.of(e.getErrorCode(), null, http.getRequestURI());
                return ResponseEntity.status(problem.getStatus())
                        .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                        .cacheControl(CacheControl.noStore())
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body(problem);
            }
            throw e;
        }
    }

    @PostMapping(value = "/logout", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> logout(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest http) {
        requireEmptyObject(body);
        // 오류(400 충돌·503)면 예외로 빠져나가 쿠키를 지우지 않는다.
        authService.logout(bearerToken(authorization), refreshCookie(http));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .cacheControl(CacheControl.noStore())
                .build();
    }

    private ResponseEntity<TokenResponse> tokens(TokenIssue issue) {
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.issue(issue.refreshToken(), issue.refreshTtl()).toString())
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(TokenResponse.from(issue));
    }

    private String refreshCookie(HttpServletRequest http) {
        Cookie cookie = WebUtils.getCookie(http, cookies.name());
        return cookie == null ? null : cookie.getValue();
    }

    private static String bearerToken(String authorization) {
        if (authorization != null && authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return authorization.substring(BEARER.length()).trim();
        }
        return null;
    }

    private static void requireEmptyObject(Map<String, Object> body) {
        if (body == null || !body.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }
}
