package com.agrihungry.auth.service;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mail.PasswordResetDispatcher;
import com.agrihungry.auth.oauth.OAuthSettings;
import com.agrihungry.auth.oauth.SocialSignupEmailProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.session.SocialSignupProofStore.CodeIssue;
import com.agrihungry.auth.session.SocialSignupProofStore.Proof;
import com.agrihungry.auth.session.SocialSignupProofStore.VerifyResult;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.RateLimitExceededException;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.domain.SocialProvider;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * 소셜 가입 이메일 확인 A-13·A-14(W11). A-8이 제공자 이메일을 신뢰할 수 없을 때({@code NEED_EMAIL_VERIFICATION}) 발급한 확인 대기 증명 쿠키에 코드를
 * 묶는다. A-14가 성공하면 같은 증명에 확인한 주소를 기록할 뿐 새 증명·토큰을 주지 않으며, A-9가 그 증명을 한 번 소비해 가입한다.
 *
 * <ul>
 *   <li>기본은 꺼짐({@code app.oauth.signup-email.enabled}). 꺼져 있으면 증명 저장소를 읽기 전에 503 {@code SIGNUP_EMAIL_UNAVAILABLE}이다. 켜려면
 *       발송 수단이 구성되어 있어야 한다(아니면 기동 거부).
 *   <li>코드는 6자리이고 저장소에는 증명 해시·정규화 이메일·코드에 묶인 HMAC만 둔다. 같은 가입 시도에서 다시 발급하면 이전 코드는 무효다.
 *   <li>발급마다 새 식별자(codeId)를 두고, A-14 확인과 미전달 무효화는 그 식별자가 지금 발급과 같을 때만 상태를 바꾼다.
 *   <li>메일은 요청 스레드 밖에서 보낸다. 전달되지 않은 것이 확실하면 그 발급만 무효화하고(증명은 남는다) 재발송 간격을 푼다. 결과 불명이면 코드는 남아 만료를
 *       따른다.
 *   <li>A-14 실패는 발급 하나당 {@link SocialSignupProofStore#MAX_CODE_FAILURES}회까지 400이고, 한도에 닿은 시도부터 그 발급은 429(다음 발급까지
 *       {@code Retry-After}, 최소 1초)다.
 *   <li>같은 이메일의 활성 계정 여부는 여기서 보지 않는다(A-13으로 계정 존재를 알아낼 수 없게). 충돌은 A-9가 409 {@code SOCIAL_EMAIL_CONFLICT}로
 *       거부하며 자동 연결하지 않는다.
 * </ul>
 *
 * 이메일·코드·증명은 로그에 남기지 않는다.
 */
@Service
public class SocialSignupEmailService {

    private static final String HMAC = "HmacSHA256";
    private static final String KEY_LABEL = "agrihungry:social-signup-email-code:v1";

    private final boolean enabled;
    private final SocialSignupProofStore proofs;
    private final PasswordResetDispatcher mail;
    private final AuthRateLimiter rateLimiter;
    private final OAuthSettings oauthSettings;
    private final Clock clock;
    private final SecretKeySpec codeKey;
    private final SecureRandom random = new SecureRandom();

    public SocialSignupEmailService(
            SocialSignupEmailProperties properties,
            SocialSignupProofStore proofs,
            PasswordResetDispatcher mail,
            AuthRateLimiter rateLimiter,
            OAuthSettings oauthSettings,
            Clock clock,
            AuthProperties authProperties) {
        if (properties.enabled() && !mail.isAvailable()) {
            throw new IllegalStateException(
                    "app.oauth.signup-email.enabled=true이면 발송 수단(app.password-reset.mail.enabled=true와 SMTP 설정)이 필요합니다.");
        }
        this.enabled = properties.enabled();
        this.proofs = proofs;
        this.mail = mail;
        this.rateLimiter = rateLimiter;
        this.oauthSettings = oauthSettings;
        this.clock = clock;
        // 서명 키를 그대로 쓰지 않고 재설정 코드와도 다른 용도의 하위 키를 만든다.
        this.codeKey =
                new SecretKeySpec(hmac(new SecretKeySpec(authProperties.jwt().secretBytes(), HMAC), KEY_LABEL), HMAC);
    }

    /** A-8이 확인 대기 증명을 발급할지. 꺼져 있으면 {@code NEED_EMAIL_VERIFICATION}은 증명 없이 끝난다. */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * A-13. 확인 대기 증명에 새 코드를 저장하고 메일을 맡긴다.
     *
     * @param signupToken 가입 증명 쿠키 값. 없거나 여럿이면 {@code null}
     * @param email {@code @ValidEmail}로 검증한 입력. 정규화해 쓴다
     * @return 코드가 실제로 유효한 남은 초. 최대 {@link SocialSignupProofStore#CODE_TTL}이며 증명의 남은 수명을 넘지 않는다
     * @throws BusinessException {@code SIGNUP_EMAIL_UNAVAILABLE}, {@code SIGNUP_TOKEN_INVALID}(없음·만료·확인 대기 증명 아님·이미 확인됨),
     *     {@code OAUTH_UNAVAILABLE}(증명의 제공자가 꺼짐), {@code TOO_MANY_REQUESTS}, {@code AUTH_STATE_UNAVAILABLE}
     */
    public long requestCode(String signupToken, String email, String clientIp) {
        Proof proof = pendingProof(signupToken);
        if (proof.emailVerified()) {
            throw invalidProof();
        }
        long wait = proof.resendAtMillis() - clock.millis();
        if (wait > 0) {
            // 간격 안의 재요청은 수신 주소·IP 한도를 쓰지 않는다. 최종 판정은 저장 스크립트가 원자적으로 다시 한다.
            throw new RateLimitExceededException(Math.ceilDiv(wait, 1000L));
        }
        String normalized = MemberInputPolicy.normalizeEmail(email);
        rateLimiter.reserveSignupEmailCode(normalized, clientIp);
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String codeId = randomId();
        CodeIssue issue = proofs.saveCode(signupToken, codeId, codeMac(signupToken, normalized, code), normalized);
        return switch (issue.outcome()) {
            case PROOF_INVALID -> throw invalidProof();
            case RESEND_TOO_SOON -> throw new RateLimitExceededException(issue.retryAfterSeconds());
            case SAVED -> {
                // 미전달 무효화는 이 발급 식별자만 가리킨다. 그 사이 새로 발급됐으면 아무것도 바꾸지 않는다.
                mail.dispatchSocialSignup(normalized, code, () -> proofs.revokeCode(signupToken, codeId));
                yield issue.expiresInSeconds();
            }
        };
    }

    /**
     * A-14. 성공하면 같은 증명에 확인한 주소를 기록한다(새 증명·토큰 없음).
     *
     * @param code {@code [0-9]{6}}으로 검증한 입력
     * @throws BusinessException {@code SIGNUP_EMAIL_UNAVAILABLE}, {@code SIGNUP_TOKEN_INVALID}, {@code OAUTH_UNAVAILABLE},
     *     {@code EMAIL_CODE_INVALID}(틀림·무효·발급 없음·이미 확인됨), {@code EMAIL_CODE_EXPIRED}, {@code TOO_MANY_REQUESTS}(이 발급의 실패
     *     한도 소진, {@code Retry-After}는 다음 발급까지), {@code AUTH_STATE_UNAVAILABLE}
     */
    public void verifyCode(String signupToken, String code) {
        Proof proof = pendingProof(signupToken);
        String sentTo = proof.pendingCodeEmail();
        String codeId = proof.pendingCodeId();
        if (sentTo.isEmpty() || codeId.isEmpty()) {
            throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
        }
        VerifyResult result = proofs.verifyCode(signupToken, codeId, codeMac(signupToken, sentTo, code));
        switch (result.verification()) {
            case VERIFIED -> {}
            case INVALID -> throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
            case EXPIRED -> throw new BusinessException(ErrorCode.EMAIL_CODE_EXPIRED);
            case LOCKED -> throw new RateLimitExceededException(result.retryAfterSeconds());
            case PROOF_INVALID -> throw invalidProof();
        }
    }

    /** 꺼짐 → 503, 확인 대기 증명이 아님 → 400, 증명의 제공자가 꺼짐 → 503(증명을 바꾸지 않는다). */
    private Proof pendingProof(String signupToken) {
        if (!enabled) {
            throw new BusinessException(ErrorCode.SIGNUP_EMAIL_UNAVAILABLE);
        }
        Proof proof =
                proofs.find(signupToken).filter(Proof::emailCheck).orElseThrow(SocialSignupEmailService::invalidProof);
        SocialProvider provider = proof.provider();
        if (oauthSettings.client(provider).isEmpty()) {
            throw new BusinessException(ErrorCode.OAUTH_UNAVAILABLE);
        }
        return proof;
    }

    /** 이 가입 시도(증명)·수신 주소·코드에 묶인 값. 다른 시도나 다른 주소로는 같은 코드가 맞지 않는다. */
    private String codeMac(String signupToken, String normalizedEmail, String code) {
        String input = SocialSignupProofStore.proofHash(signupToken) + ":" + normalizedEmail + ":" + code;
        return HexFormat.of().formatHex(hmac(codeKey, input));
    }

    /** 발급 식별자. 128비트 난수, 비밀 값은 아니지만 추측할 수 없게 한다. */
    private String randomId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256을 사용할 수 없습니다.", e);
        }
    }

    private static BusinessException invalidProof() {
        return new BusinessException(ErrorCode.SIGNUP_TOKEN_INVALID);
    }
}
