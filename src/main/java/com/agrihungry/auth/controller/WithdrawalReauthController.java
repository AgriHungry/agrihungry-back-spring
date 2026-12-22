package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.PasswordResetCodeResponse;
import com.agrihungry.auth.dto.ReauthStartResponse;
import com.agrihungry.auth.dto.ReauthTokenResponse;
import com.agrihungry.auth.oauth.WithdrawalReauthSettings;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.OAuthLoginService;
import com.agrihungry.auth.service.WithdrawalReauthService;
import com.agrihungry.auth.service.WithdrawalReauthService.Callback;
import com.agrihungry.auth.service.WithdrawalReauthService.Proof;
import com.agrihungry.auth.service.WithdrawalReauthService.Start;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 소셜 탈퇴 재인증 M-15·M-16·M-17·M-18. 기본 꺼짐({@code app.oauth.withdrawal-reauth.enabled}).
 *
 * <ul>
 *   <li>M-15는 본인(Bearer)만. 200 {@code {authorizationUrl}}과 시작 쿠키(HttpOnly, SameSite=Lax)를 준다.
 *   <li>M-16은 제공자에서 돌아오는 최상위 GET이다. 설정한 고정 FE 주소로 302하고 query에는 {@code status}(SUCCESS·NEED_EMAIL_CODE·FAILED)만 넣는다. 확인
 *       기록은 HttpOnly 쿠키로만 보낸다.
 *   <li>M-17·M-18은 본인(Bearer) + 확인 쿠키다. Origin은 {@code CredentialedRequestFilter}가 먼저 확인한다. M-17은 {@code {}} 또는
 *       {@code {"code":"000000"}}, M-18은 {@code {}}만 받는다(그 밖은 400 {@code INVALID_INPUT}).
 * </ul>
 *
 * 오류 응답은 쿠키를 건드리지 않는다. 확인 쿠키는 M-17이 증명을 발급할 때만 지운다.
 */
@RestController
@RequiredArgsConstructor
public class WithdrawalReauthController {

    private static final Pattern CODE = Pattern.compile("[0-9]{6}");

    private final WithdrawalReauthService reauth;
    private final WithdrawalReauthSettings settings;
    private final OAuthCookieFactory cookies;
    private final ClientIpResolver ipResolver;

    /** M-15. */
    @PostMapping("/api/v1/auth/oauth2/{provider}/reauth")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ReauthStartResponse> start(
            @AuthenticationPrincipal AuthenticatedMember member, @PathVariable("provider") String path) {
        SocialProvider provider = OAuthLoginService.provider(path);
        Start start = reauth.start(member, provider);
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.reauthState(provider, start.browserToken()).toString())
                .cacheControl(CacheControl.noStore())
                .body(new ReauthStartResponse(start.authorizationUrl().toString()));
    }

    /** M-16. */
    @GetMapping("/api/v1/auth/oauth2/{provider}/reauth/callback")
    public ResponseEntity<Void> callback(@PathVariable("provider") String path, HttpServletRequest http) {
        SocialProvider provider = OAuthLoginService.provider(path);
        Callback callback = reauth.callback(
                provider, http.getParameterMap(), singleCookie(http, cookies.reauthStateName(provider)));
        URI destination = UriComponentsBuilder.fromUriString(settings.feCallbackUrl())
                .queryParam("status", callback.status().name())
                .build(true)
                .toUri();
        // 콜백 URL에는 인가 코드가 있으므로 응답 저장과 Referer 전달을 막는다.
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.FOUND)
                .location(destination)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer");
        if (callback.attemptConsumed()) {
            response.header(
                    HttpHeaders.SET_COOKIE, cookies.clearReauthState(provider).toString());
        }
        if (callback.pendingToken() != null) {
            response.header(
                    HttpHeaders.SET_COOKIE,
                    cookies.reauthPending(callback.pendingToken()).toString());
        }
        return response.build();
    }

    /** M-17. */
    @PostMapping(value = "/api/v1/members/me/withdrawal-verifications", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ReauthTokenResponse> verify(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body,
            HttpServletRequest http) {
        Proof proof = reauth.verify(member, singleCookie(http, cookies.reauthPendingName()), code(body));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.clearReauthPending().toString())
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(new ReauthTokenResponse(proof.reauthToken(), proof.expiresIn()));
    }

    /** M-18. 202이며 쿠키를 바꾸지 않는다. 메일은 응답 뒤에 나간다. */
    @PostMapping(
            value = "/api/v1/members/me/withdrawal-verifications/email-codes",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<PasswordResetCodeResponse> requestEmailCode(
            @AuthenticationPrincipal AuthenticatedMember member,
            @RequestBody Map<String, Object> body,
            HttpServletRequest http) {
        if (body == null || !body.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        long expiresIn = reauth.requestEmailCode(
                member, singleCookie(http, cookies.reauthPendingName()), ipResolver.resolve(http));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .cacheControl(CacheControl.noStore())
                .body(new PasswordResetCodeResponse(expiresIn));
    }

    /** {@code {}}이면 {@code null}, {@code {"code":"<6자리 숫자 문자열>"}}이면 그 값. 그 밖(다른 키·null·숫자 값·형식 오류)은 실패 횟수에 넣지 않고 400이다. */
    static String code(Map<String, Object> body) {
        if (body == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        if (body.isEmpty()) {
            return null;
        }
        if (body.size() == 1
                && body.get("code") instanceof String code
                && CODE.matcher(code).matches()) {
            return code;
        }
        throw new BusinessException(ErrorCode.INVALID_INPUT);
    }

    /** 같은 이름이 여럿이면 어느 것이 우리가 심은 값인지 알 수 없어 쓰지 않는다. */
    private static String singleCookie(HttpServletRequest http, String name) {
        Cookie[] all = http.getCookies();
        if (all == null) {
            return null;
        }
        List<String> values = Arrays.stream(all)
                .filter(cookie -> name.equals(cookie.getName()))
                .map(Cookie::getValue)
                .toList();
        return values.size() == 1 ? values.get(0) : null;
    }
}
