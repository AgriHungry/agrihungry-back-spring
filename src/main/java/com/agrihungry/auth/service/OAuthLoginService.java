package com.agrihungry.auth.service;

import com.agrihungry.auth.oauth.OAuthProviderClient;
import com.agrihungry.auth.oauth.OAuthProviderException;
import com.agrihungry.auth.oauth.OAuthSettings;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.service.SocialLoginService.SocialLoginResult;
import com.agrihungry.auth.service.SocialLoginService.Status;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.OAuthStateStore.Attempt;
import com.agrihungry.auth.session.OAuthStateStore.Grant;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.dto.SignupRequest;
import com.agrihungry.member.service.SocialSignupService;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 소셜 로그인 시작(A-7)과 콜백(A-8). state를 검증·소비한 뒤에만 제공자와 통신한다. 로그에는 제공자 이름과 고정 사유·예외 종류만 남긴다(code·state·토큰·식별자·이메일
 * 없음).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OAuthLoginService {

    private static final int MAX_CODE_LENGTH = 2048;

    private final OAuthSettings settings;
    private final OAuthStateStore states;
    private final SocialLoginService socialLogin;
    private final AuthRateLimiter rateLimiter;
    private final SocialSignupService socialSignup;

    /** 경로의 제공자 이름. 소문자 정확 일치만 받는다. */
    public static SocialProvider provider(String path) {
        return switch (path) {
            case "google" -> SocialProvider.GOOGLE;
            case "naver" -> SocialProvider.NAVER;
            default -> throw new BusinessException(ErrorCode.UNSUPPORTED_PROVIDER);
        };
    }

    /**
     * @throws BusinessException {@code OAUTH_UNAVAILABLE}(꺼짐), {@code TOO_MANY_REQUESTS}, {@code AUTH_STATE_UNAVAILABLE}
     */
    public Start start(SocialProvider provider, String clientIp) {
        OAuthProviderClient client = client(provider);
        // 인증 없이 Redis(noeviction)에 기록을 만드는 경로다.
        rateLimiter.checkOAuthStart(clientIp);
        Attempt attempt = states.issue(provider);
        URI location = client.authorizationUri(
                settings.redirectUri(provider),
                attempt.state(),
                attempt.nonce(),
                OAuthStateStore.codeChallenge(attempt.codeVerifier()));
        return new Start(location, attempt.browserToken());
    }

    /**
     * @param parameters 콜백 query 전체. 같은 이름이 두 번 오면 거부한다
     * @param browserToken 시작할 때 심은 쿠키 값. 없거나 여럿이면 {@code null}
     * @throws BusinessException {@code OAUTH_UNAVAILABLE}. 그 밖의 실패는 {@code FAILED} 결과다
     */
    public Callback callback(SocialProvider provider, Map<String, String[]> parameters, String browserToken) {
        OAuthProviderClient client = client(provider);
        if (parameters.values().stream().anyMatch(values -> values.length != 1)) {
            return rejected(provider, "duplicate parameter");
        }
        boolean consumed = false;
        try {
            Optional<Grant> grant = states.consume(provider, value(parameters, "state"), browserToken);
            if (grant.isEmpty()) {
                return rejected(provider, "state rejected");
            }
            consumed = true;
            if (parameters.containsKey("error")) {
                // 사용자의 취소를 포함한 제공자 오류.
                return failed(provider, "provider returned error");
            }
            String code = value(parameters, "code");
            if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) {
                return failed(provider, "code missing or too long");
            }
            String issuer = value(parameters, "iss");
            if (issuer != null && !client.acceptsResponseIssuer(issuer)) {
                return failed(provider, "response issuer mismatch");
            }
            VerifiedProviderIdentity identity = client.authenticate(
                    code,
                    settings.redirectUri(provider),
                    grant.get().codeVerifier(),
                    grant.get().nonce());
            return new Callback(socialLogin.handle(identity), true);
        } catch (OAuthProviderException e) {
            return failed(provider, e.getMessage());
        } catch (RuntimeException e) {
            // 브라우저 이동이라 ProblemDetail 대신 FAILED로 돌려보낸다. 예외 메시지는 남기지 않는다.
            log.error(
                    "oauth callback error. provider={} cause={}",
                    provider,
                    e.getClass().getSimpleName());
            return new Callback(SocialLoginResult.of(Status.FAILED), consumed);
        }
    }

    /**
     * A-9 소셜 최초 가입. 제공자를 모두 껐으면 증명 저장소를 읽기 전에, 증명의 제공자만 껐으면 증명을 소비하기 전에 503 {@code OAUTH_UNAVAILABLE}이다. 나머지
     * 규칙(일회 소비, 약관·닉네임·이메일 충돌)은 {@link SocialSignupService}를 따른다. 세션은 만들지 않는다.
     *
     * @param signupToken 가입 증명 쿠키 값. 없거나 여럿이면 {@code null}
     */
    public Member signUp(String signupToken, String nickname, SignupRequest.Agreements agreements) {
        if (!settings.anyEnabled()) {
            throw new BusinessException(ErrorCode.OAUTH_UNAVAILABLE);
        }
        return socialSignup.signUp(
                signupToken,
                nickname,
                agreements,
                provider -> settings.client(provider).isPresent());
    }

    public String feCallbackUrl() {
        return settings.feCallbackUrl();
    }

    private OAuthProviderClient client(SocialProvider provider) {
        return settings.client(provider).orElseThrow(() -> new BusinessException(ErrorCode.OAUTH_UNAVAILABLE));
    }

    private static String value(Map<String, String[]> parameters, String name) {
        String[] values = parameters.get(name);
        return values == null ? null : values[0];
    }

    /** 이 브라우저의 시도로 확인되지 않은 콜백. 진행 중인 시도의 쿠키를 건드리지 않는다. */
    private static Callback rejected(SocialProvider provider, String reason) {
        log.warn("oauth callback rejected. provider={} reason={}", provider, reason);
        return new Callback(SocialLoginResult.of(Status.FAILED), false);
    }

    private static Callback failed(SocialProvider provider, String reason) {
        log.warn("oauth callback failed. provider={} reason={}", provider, reason);
        return new Callback(SocialLoginResult.of(Status.FAILED), true);
    }

    /** 제공자로 보낼 위치와 브라우저에 심을 값. */
    public record Start(URI location, String browserToken) {

        @Override
        public String toString() {
            return "Start[]";
        }
    }

    /** @param attemptConsumed 이 브라우저의 시도를 소비했다. 참일 때만 시도·가입 증명 쿠키를 정리한다 */
    public record Callback(SocialLoginResult result, boolean attemptConsumed) {}
}
