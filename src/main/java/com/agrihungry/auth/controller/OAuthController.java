package com.agrihungry.auth.controller;

import com.agrihungry.auth.ratelimit.ClientIpResolver;
import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.auth.service.OAuthLoginService;
import com.agrihungry.auth.service.OAuthLoginService.Callback;
import com.agrihungry.auth.service.OAuthLoginService.Start;
import com.agrihungry.member.domain.SocialProvider;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/** A-7 소셜 로그인 시작, A-8 콜백. 콜백의 FE 이동 주소는 설정값 하나이고 query에는 {@code status}만 넣는다. 토큰·가입 증명은 쿠키로만 보낸다. */
@RestController
@RequestMapping("/api/v1/auth/oauth2")
@RequiredArgsConstructor
public class OAuthController {

    private final OAuthLoginService oauth;
    private final OAuthCookieFactory cookies;
    private final RefreshCookieFactory refreshCookies;
    private final ClientIpResolver ipResolver;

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
