package com.agrihungry.auth.controller;

import com.agrihungry.auth.dto.PasswordResetCodeResponse;
import com.agrihungry.auth.dto.SignupEmailCodeRequest;
import com.agrihungry.auth.dto.SignupEmailVerificationRequest;
import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.auth.service.OAuthLoginService;
import com.agrihungry.auth.service.OAuthLoginService.Callback;
import com.agrihungry.auth.service.OAuthLoginService.Start;
import com.agrihungry.auth.service.SocialSignupEmailService;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.dto.SignupResponse;
import com.agrihungry.member.dto.SocialSignupRequest;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * A-7 소셜 로그인 시작, A-8 콜백, A-9 소셜 최초 가입, A-13·A-14 가입 이메일 확인. 콜백의 FE 이동 주소는 설정값 하나이고 query에는 {@code status}만 넣는다. 토큰·가입 증명은 쿠키로만
 * 보낸다.
 */
@RestController
@RequestMapping("/api/v1/auth/oauth2")
@RequiredArgsConstructor
public class OAuthController {

    private final OAuthLoginService oauth;
    private final OAuthCookieFactory cookies;
    private final RefreshCookieFactory refreshCookies;
    private final ClientIpResolver ipResolver;
    private final SocialSignupEmailService signupEmail;

    @GetMapping("/{provider}")
    public ResponseEntity<Void> start(@PathVariable("provider") String path, HttpServletRequest http) {
        SocialProvider provider = OAuthLoginService.provider(path);
        Start start = oauth.start(provider, ipResolver.resolve(http));
        return redirect(start.location())
                .header(
                        HttpHeaders.SET_COOKIE,
                        cookies.state(provider, start.browserToken()).toString())
                .build();
    }

    @GetMapping("/{provider}/callback")
    public ResponseEntity<Void> callback(@PathVariable("provider") String path, HttpServletRequest http) {
        SocialProvider provider = OAuthLoginService.provider(path);
        Callback callback =
                oauth.callback(provider, http.getParameterMap(), singleCookie(http, cookies.stateName(provider)));
        URI destination = UriComponentsBuilder.fromUriString(oauth.feCallbackUrl())
                .queryParam("status", callback.result().status().name())
                .build(true)
                .toUri();
        ResponseEntity.BodyBuilder response = redirect(destination);
        if (callback.attemptConsumed()) {
            String signupToken = callback.result().signupToken();
            response.header(
                    HttpHeaders.SET_COOKIE,
                    cookies.clearState(provider).toString(),
                    (signupToken == null ? cookies.clearSignupProof() : cookies.signupProof(signupToken)).toString());
        }
        TokenIssue session = callback.result().session();
        if (session != null) {
            response.header(
                    HttpHeaders.SET_COOKIE,
                    refreshCookies
                            .issue(session.refreshToken(), session.refreshTtl())
                            .toString());
        }
        return response.build();
    }

    /**
     * A-9 소셜 최초 가입. 증명은 A-8이 심은 HttpOnly 쿠키에서만 읽고(없거나 같은 이름이 여럿이면 {@code SIGNUP_TOKEN_INVALID}), Origin은
     * {@code CredentialedRequestFilter}가 먼저 확인한다. 성공하면 201과 A-3과 같은 본문·Location을 주고 증명 쿠키를 지운다. 토큰·세션은 주지 않으며 FE는
     * 로그인 화면으로 이동한다.
     *
     * <p>쿠키는 201일 때만 지운다. 오류는 공통 ProblemDetail이고 쿠키를 건드리지 않는다. 없음·중복·사용된 증명으로 거부할 때 지우면 같은 브라우저의 다른 로그인
     * 흐름이 새로 받은 증명까지 지울 수 있기 때문이다.
     */
    @PostMapping(value = "/signup", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SignupResponse> signUp(
            @Valid @RequestBody SocialSignupRequest request, HttpServletRequest http) {
        Member member =
                oauth.signUp(singleCookie(http, cookies.signupProofName()), request.nickname(), request.agreements());
        return ResponseEntity.created(URI.create("/api/v1/members/" + member.getId()))
                .header(HttpHeaders.SET_COOKIE, cookies.clearSignupProof().toString())
                .cacheControl(CacheControl.noStore())
                .body(SignupResponse.from(member));
    }

    /**
     * A-13 소셜 가입 이메일 확인 코드 발송. 증명은 A-8이 심은 HttpOnly 쿠키에서만 읽고 Origin은 A-9와 같은 필터가 먼저 확인한다. 202
     * {@code {expiresIn}}(코드의 실제 남은 초: 최대 300, 증명 만료로 잘림)이며 쿠키를 바꾸지 않는다. 메일은 응답 뒤에 나간다.
     */
    @PostMapping(value = "/signup-email/codes", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PasswordResetCodeResponse> requestSignupEmailCode(
            @Valid @RequestBody SignupEmailCodeRequest request, HttpServletRequest http) {
        long expiresIn = signupEmail.requestCode(
                singleCookie(http, cookies.signupProofName()), request.email(), ipResolver.resolve(http));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .cacheControl(CacheControl.noStore())
                .body(new PasswordResetCodeResponse(expiresIn));
    }

    /** A-14. 204이며 새 증명·토큰·쿠키를 주지 않는다. 같은 증명 쿠키로 A-9를 호출한다. */
    @PostMapping(value = "/signup-email/verifications", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> verifySignupEmail(
            @Valid @RequestBody SignupEmailVerificationRequest request, HttpServletRequest http) {
        signupEmail.verifyCode(singleCookie(http, cookies.signupProofName()), request.code());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /** 콜백 URL에는 인가 코드가 있으므로 응답 저장과 Referer 전달을 막는다. */
    private static ResponseEntity.BodyBuilder redirect(URI location) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(location)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer");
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
