package com.agrihungry.auth.service;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mail.PasswordResetDispatcher;
import com.agrihungry.auth.oauth.OAuthProviderClient;
import com.agrihungry.auth.oauth.OAuthProviderException;
import com.agrihungry.auth.oauth.ProviderReauthentication;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.oauth.ProviderTokenCustody;
import com.agrihungry.auth.oauth.WithdrawalReauthSettings;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.session.AuthSessionStore.SessionState;
import com.agrihungry.auth.session.OAuthStateStore;
import com.agrihungry.auth.session.WithdrawalReauthStore;
import com.agrihungry.auth.session.WithdrawalReauthStore.Attempt;
import com.agrihungry.auth.session.WithdrawalReauthStore.Binding;
import com.agrihungry.auth.session.WithdrawalReauthStore.CodeIssue;
import com.agrihungry.auth.session.WithdrawalReauthStore.Grant;
import com.agrihungry.auth.session.WithdrawalReauthStore.PendingRead;
import com.agrihungry.auth.session.WithdrawalReauthStore.ProofIssue;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.RateLimitExceededException;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper.ReauthTarget;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 소셜 탈퇴 재인증 M-15·M-16·M-17·M-18(W10). 결과는 M-6이 한 번 소비하는 {@code reauthToken}이다.
 *
 * <ol>
 *   <li>M-15: 로그인한 본인이 그 제공자의 활성 연결을 가졌을 때만, 회원·세션·{@code auth_version}·브라우저(쿠키)·제공자에 묶은 state로 제공자 재인증 URL을 만든다.
 *   <li>M-16: state를 브라우저·제공자와 대조해 한 번 소비한 뒤에만 제공자와 통신한다. 같은 클라이언트·검증(서명·iss·aud·nonce·PKCE)으로 식별을 얻고, 시작한 세션이 살아
 *       있고 회원·버전이 같으며 식별자가 <b>그 회원의 활성 연결과 정확히 같을</b> 때만 확인 기록을 만든다. Google은 서명된 {@code auth_time}이 시작 시각(초) 이후일
 *       때만 {@code SUCCESS}, 없거나 쓸 수 없거나 이전이면 {@code NEED_EMAIL_CODE}다. 네이버는 {@code auth_type=reauthenticate}와 식별자 일치로
 *       {@code SUCCESS}다. 다른 세션의 기록은 만들 수 없다(바인딩은 state에서만 온다).
 *   <li>M-18: 메일 확인이 남은 기록에서만, 서버에 저장된 회원 {@code email}로 6자리 코드를 보낸다. {@code email_verified_at}이 있거나, 이 기록의
 *       제공자·식별자와 같은 활성 연결의 {@code provider_email}(가입 때 제공자가 검증해 준 주소)이 그 {@code email}과 같을 때만이다(2026-12-17 결정).
 *       요청 본문 주소·재인증 때 제공자가 준 이메일은 쓰지 않는다. 아니면 503 {@code REAUTH_UNAVAILABLE}(운영 지원 안내).
 *   <li>M-17: 확인 기록을 소비하면서 같은 스크립트에서 증명을 만든다. 메일 확인 기록은 맞는 코드가 있어야 한다.
 * </ol>
 *
 * 로그에는 제공자 이름과 고정 사유·예외 종류만 남긴다(code·state·쿠키·증명·코드·식별자·이메일·제공자 token 없음).
 *
 * <p>SCRUM-27 3단계: 폐기 작업자 설정이 켜져 있으면({@link ProviderTokenCipher} 빈이 있음) M-16에서 연결 일치를 확인한 뒤에만 그 시도의 access token을 암호화해
 * 확인 기록에 두고, M-17이 증명으로 옮긴다(M-18 메일 확인을 거쳐도 그대로). 꺼져 있으면 token을 보관하지 않는다.
 */
@Slf4j
@Service
public class WithdrawalReauthService {

    private static final int MAX_CODE_LENGTH = 2048;
    private static final Pattern SUBJECT = Pattern.compile("[\\x21-\\x7E]{1,255}");
    private static final String HMAC = "HmacSHA256";
    private static final String KEY_LABEL = "agrihungry:withdrawal-reauth-code:v1";

    private final WithdrawalReauthSettings settings;
    private final WithdrawalReauthStore store;
    private final AuthRateLimiter rateLimiter;
    private final MemberPasswordMapper members;
    private final AuthSessionStore sessions;
    private final PasswordResetDispatcher mail;
    private final Clock clock;
    private final SecretKeySpec codeKey;
    private final ObjectProvider<ProviderTokenCipher> tokenCipher;
    private final SecureRandom random = new SecureRandom();

    /**
     * @param tokenCipher 폐기 작업자 설정({@code app.oauth.revocation.worker.enabled=true})이 만든 검증된 암호화 빈. 없으면(기본) token을 보관하지 않는다
     */
    public WithdrawalReauthService(
            WithdrawalReauthSettings settings,
            WithdrawalReauthStore store,
            AuthRateLimiter rateLimiter,
            MemberPasswordMapper members,
            AuthSessionStore sessions,
            PasswordResetDispatcher mail,
            Clock clock,
            AuthProperties authProperties,
            ObjectProvider<ProviderTokenCipher> tokenCipher) {
        this.tokenCipher = tokenCipher;
        this.settings = settings;
        this.store = store;
        this.rateLimiter = rateLimiter;
        this.members = members;
        this.sessions = sessions;
        this.mail = mail;
        this.clock = clock;
        // 서명 키를 그대로 쓰지 않고 재설정·가입 코드와 다른 용도의 하위 키를 만든다.
        this.codeKey =
                new SecretKeySpec(hmac(new SecretKeySpec(authProperties.jwt().secretBytes(), HMAC), KEY_LABEL), HMAC);
    }

    public boolean isEnabled() {
        return settings.enabled();
    }

    // ---- M-15 ----

    /**
     * @throws BusinessException {@code REAUTH_UNAVAILABLE}(꺼짐·제공자 꺼짐·그 제공자 연결 없음), {@code AUTH_UNAUTHORIZED}(회원·버전 변경),
     *     {@code TOO_MANY_REQUESTS}, {@code AUTH_STATE_UNAVAILABLE}
     */
    public Start start(AuthenticatedMember member, SocialProvider provider) {
        OAuthProviderClient client =
                settings.client(provider).orElseThrow(() -> new BusinessException(ErrorCode.REAUTH_UNAVAILABLE));
        currentTarget(member);
        if (guarded("links", () -> members.countActiveProviderLinks(member.memberId(), provider.name())) < 1) {
            throw new BusinessException(ErrorCode.REAUTH_UNAVAILABLE);
        }
        rateLimiter.checkWithdrawalReauthStart(member.memberId());
        Attempt attempt = store.issueState(provider, binding(member));
        URI location = client.reauthenticationUri(
                settings.redirectUri(provider),
                attempt.state(),
                attempt.nonce(),
                OAuthStateStore.codeChallenge(attempt.codeVerifier()));
        return new Start(location, attempt.browserToken());
    }

    // ---- M-16 ----

    /**
     * @param parameters 콜백 query 전체. 같은 이름이 두 번 오면 거부한다
     * @param browserToken M-15가 심은 쿠키 값. 없거나 여럿이면 {@code null}
     * @throws BusinessException {@code REAUTH_UNAVAILABLE}(꺼짐: 돌아갈 FE 주소가 없다). 그 밖의 실패는 {@code FAILED}다
     */
    public Callback callback(SocialProvider provider, Map<String, String[]> parameters, String browserToken) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.REAUTH_UNAVAILABLE);
        }
        Optional<OAuthProviderClient> client = settings.client(provider);
        if (client.isEmpty()) {
            return rejected(provider, "provider disabled");
        }
        if (parameters.values().stream().anyMatch(values -> values.length != 1)) {
            return rejected(provider, "duplicate parameter");
        }
        boolean consumed = false;
        try {
            Optional<Grant> grant = store.consumeState(provider, value(parameters, "state"), browserToken);
            if (grant.isEmpty()) {
                return rejected(provider, "state rejected");
            }
            consumed = true;
            if (parameters.containsKey("error")) {
                return failed(provider, "provider returned error");
            }
            String code = value(parameters, "code");
            if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) {
                return failed(provider, "code missing or too long");
            }
            String issuer = value(parameters, "iss");
            if (issuer != null && !client.get().acceptsResponseIssuer(issuer)) {
                return failed(provider, "response issuer mismatch");
            }
            // 교환 직전 서버 시각. 실제 수령보다 늦지 않으므로 폐기 보관 상한(수령 + 50분)을 늘리지 않는다.
            Instant tokenReceivedAt = clock.instant();
            ProviderReauthentication result = client.get()
                    .reauthenticate(
                            code,
                            settings.redirectUri(provider),
                            grant.get().codeVerifier(),
                            grant.get().nonce());
            return verified(provider, grant.get(), result, tokenReceivedAt);
        } catch (OAuthProviderException e) {
            return failed(provider, e.getMessage());
        } catch (RuntimeException e) {
            // 브라우저 이동이라 ProblemDetail 대신 FAILED로 돌려보낸다. 예외 메시지는 남기지 않는다.
            log.error(
                    "withdrawal reauth callback error. provider={} cause={}",
                    provider,
                    e.getClass().getSimpleName());
            return new Callback(Status.FAILED, null, consumed);
        }
    }

    /**
     * 검증한 식별이 시작한 회원·세션의 같은 제공자 계정인지 다시 확인한 뒤에만 확인 기록을 만든다. 폐기 token 캡처가 켜져 있으면 <b>이 확인을 모두 통과한 뒤에만</b>
     * access token을 그 회원·제공자로 암호화해 확인 기록에 함께 둔다. 그 밖의 경로(다른 계정·세션 종료·실패)에서는 token을 버린다.
     */
    private Callback verified(
            SocialProvider provider, Grant grant, ProviderReauthentication result, Instant tokenReceivedAt) {
        VerifiedProviderIdentity identity = result.identity();
        if (identity == null
                || identity.provider() != provider
                || identity.subject() == null
                || !SUBJECT.matcher(identity.subject()).matches()) {
            return failed(provider, "identity unusable");
        }
        Binding binding = grant.binding();
        Optional<SessionState> session = sessions.find(binding.sessionId());
        if (session.isEmpty()
                || session.get().memberId() != binding.memberId()
                || session.get().authVersion() != binding.authVersion()) {
            return failed(provider, "session ended");
        }
        Optional<ReauthTarget> target = members.findReauthTarget(binding.memberId());
        if (target.isEmpty() || target.get().authVersion() != binding.authVersion()) {
            return failed(provider, "member changed");
        }
        if (members.countActiveSocialLink(binding.memberId(), provider.name(), identity.subject()) != 1) {
            return failed(provider, "different provider account");
        }
        boolean emailRequired =
                provider == SocialProvider.GOOGLE && !freshLogin(result.authTime(), grant.requestedAtSecond());
        ProviderTokenCustody custody = custody(provider, binding.memberId(), result.accessToken(), tokenReceivedAt);
        String pendingToken = store.issuePending(binding, provider, identity.subject(), emailRequired, custody);
        if (emailRequired) {
            log.info("withdrawal reauth needs email code. provider={}", provider);
        }
        return new Callback(emailRequired ? Status.NEED_EMAIL_CODE : Status.SUCCESS, pendingToken, true);
    }

    /**
     * 캡처가 꺼져 있거나(암호화 빈 없음) token이 없거나 암호화할 수 없는 값이면 {@code null}: 확인 기록은 token 없이 만들어지고, M-6이 그 연결을 {@code NEEDS_REAUTH}로
     * 남긴다. token·예외 메시지는 로그에 남기지 않는다.
     */
    private ProviderTokenCustody custody(
            SocialProvider provider, long memberId, String accessToken, Instant tokenReceivedAt) {
        ProviderTokenCipher cipher = tokenCipher.getIfAvailable();
        if (cipher == null) {
            return null;
        }
        if (accessToken == null) {
            log.warn("withdrawal reauth provider returned no access token; not kept. provider={}", provider);
            return null;
        }
        try {
            return new ProviderTokenCustody(cipher.encrypt(provider, memberId, accessToken), tokenReceivedAt);
        } catch (RuntimeException e) {
            log.warn(
                    "withdrawal reauth access token not kept. provider={} cause={}",
                    provider,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 초 단위 {@code auth_time}이 M-15 시각(초, 내림)보다 <b>엄격히 뒤</b>이고 서버의 현재 시각보다 미래가 아니어야 새 로그인이다. 같은 초는 M-15 뒤의 인증임을
     * 증명하지 못하므로 메일 확인으로 보낸다. 판단 근거는 이 재인증 시도의 서명된 ID 토큰뿐이며 A-8 로그인·계정 선택·동의는 쓰지 않는다.
     */
    boolean freshLogin(Instant authTime, long requestedAtSecond) {
        return authTime != null
                && authTime.getEpochSecond() > requestedAtSecond
                && authTime.getEpochSecond() <= clock.instant().getEpochSecond();
    }

    // ---- M-17 ----

    /**
     * @param pendingToken M-16이 심은 확인 쿠키 값. 없거나 여럿이면 {@code null}
     * @param code OAuth 확인 기록이면 {@code null}, 메일 확인 기록이면 {@code [0-9]{6}}으로 검증한 입력
     * @throws BusinessException {@code REAUTH_REQUIRED}(기록 없음·만료·사용됨·꺼짐), {@code REAUTH_TOKEN_INVALID}(다른 회원·세션·버전의 기록),
     *     {@code EMAIL_CODE_INVALID}(틀림·발급 없음·무효, 코드가 필요한데 없음·필요 없는데 있음), {@code EMAIL_CODE_EXPIRED},
     *     {@code TOO_MANY_REQUESTS}(이 발급의 실패 한도 소진), {@code AUTH_STATE_UNAVAILABLE}
     */
    public Proof verify(AuthenticatedMember member, String pendingToken, String code) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
        }
        Binding binding = binding(member);
        ProofIssue issue;
        if (code == null) {
            issue = store.issueProof(pendingToken, binding, null, null);
        } else {
            PendingRead read = store.readPending(pendingToken, binding);
            requireUsable(read.status(), ErrorCode.REAUTH_TOKEN_INVALID);
            if (!read.emailRequired() || read.codeId().isEmpty()) {
                throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
            }
            // 발송(M-18)과 같은 판단으로 주소를 고른다. 다른 주소로는 같은 코드가 맞지 않는다.
            Recipient recipient =
                    recipient(currentTarget(member), member.memberId(), read).orElse(null);
            if (recipient == null) {
                throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
            }
            issue = store.issueProof(
                    pendingToken,
                    binding,
                    codeMac(pendingToken, member.memberId(), recipient.email(), code),
                    read.codeId());
        }
        return switch (issue.outcome()) {
            case ISSUED -> new Proof(issue.reauthToken(), issue.expiresInSeconds());
            case MISSING -> throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
            case OTHER_BINDING -> throw new BusinessException(ErrorCode.REAUTH_TOKEN_INVALID);
            case CODE_EXPIRED -> throw new BusinessException(ErrorCode.EMAIL_CODE_EXPIRED);
            case LOCKED -> throw new RateLimitExceededException(issue.retryAfterSeconds());
            case CODE_REQUIRED, CODE_NOT_EXPECTED, CODE_INVALID ->
                throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
        };
    }

    // ---- M-18 ----

    /**
     * @return 코드가 실제로 유효한 남은 초. 최대 {@link WithdrawalReauthStore#CODE_TTL}이며 확인 기록의 남은 수명을 넘지 않는다
     * @throws BusinessException {@code REAUTH_REQUIRED}(기록 없음·만료·다른 세션·메일 확인이 필요 없음), {@code REAUTH_UNAVAILABLE}(꺼짐·발송
     *     수단 없음·보낼 수 있는 회원 이메일 없음), {@code AUTH_UNAUTHORIZED}, {@code TOO_MANY_REQUESTS}, {@code AUTH_STATE_UNAVAILABLE}
     */
    public long requestEmailCode(AuthenticatedMember member, String pendingToken, String clientIp) {
        if (!settings.enabled()) {
            throw new BusinessException(ErrorCode.REAUTH_UNAVAILABLE);
        }
        Binding binding = binding(member);
        PendingRead read = store.readPending(pendingToken, binding);
        requireUsable(read.status(), ErrorCode.REAUTH_REQUIRED);
        if (!read.emailRequired()) {
            throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
        }
        if (!mail.isAvailable()) {
            throw unavailable("mail transport unavailable");
        }
        ReauthTarget target = currentTarget(member);
        // DB에 저장된 값만 쓴다. 요청 본문·이번 재인증에서 제공자가 준 이메일은 쓰지 않는다.
        Recipient recipient =
                recipient(target, member.memberId(), read).orElseThrow(() -> unavailable("no verified member email"));
        long wait = read.resendAtMillis() - clock.millis();
        if (wait > 0) {
            // 간격 안의 재요청은 회원·IP 한도를 쓰지 않는다. 최종 판정은 저장 스크립트가 원자적으로 다시 한다.
            throw new RateLimitExceededException(Math.ceilDiv(wait, 1000L));
        }
        rateLimiter.reserveWithdrawalEmailCode(member.memberId(), clientIp);
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String codeId = randomId();
        String email = recipient.email();
        CodeIssue issue =
                store.saveCode(pendingToken, binding, codeId, codeMac(pendingToken, member.memberId(), email, code));
        return switch (issue.outcome()) {
            case SAVED -> {
                if (recipient.viaProviderEmail()) {
                    log.info("withdrawal reauth email code sent to provider-verified signup address");
                }
                // 미전달 무효화는 이 발급 식별자만 가리킨다. 그 사이 새로 발급됐으면 아무것도 바꾸지 않는다.
                mail.dispatchWithdrawal(email, code, () -> store.revokeCode(pendingToken, codeId));
                yield issue.expiresInSeconds();
            }
            case RESEND_TOO_SOON -> throw new RateLimitExceededException(issue.retryAfterSeconds());
            case MISSING, OTHER_BINDING, NOT_REQUIRED -> throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
        };
    }

    // ---- 공통 ----

    static Binding binding(AuthenticatedMember member) {
        return new Binding(member.memberId(), member.sessionId(), member.authVersion());
    }

    private static void requireUsable(WithdrawalReauthStore.PendingStatus status, ErrorCode otherBinding) {
        switch (status) {
            case FOUND -> {}
            case MISSING -> throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
            case OTHER_BINDING -> throw new BusinessException(otherBinding);
        }
    }

    /** 요청 access token과 같은 버전의 활성 회원. 아니면 401(인증 필터 뒤의 변경). DB 오류는 503. */
    private ReauthTarget currentTarget(AuthenticatedMember member) {
        return guarded("target", () -> members.findReauthTarget(member.memberId()))
                .filter(found -> found.authVersion() == member.authVersion())
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
    }

    /**
     * M-18·M-17이 함께 쓰는 수신 주소 판단. 서버에 저장된 {@code member.email}만 돌려준다. 형식이 유효해야 하며, 아래 중 하나여야 한다.
     *
     * <ol>
     *   <li>{@code email_verified_at}이 있다.
     *   <li>이 확인 기록의 제공자·식별자와 같은 활성 연결의 {@code provider_email}(가입 당시 제공자가 검증해 준 주소)이 있고 {@code member.email}과 같다(정규화 후 비교).
     * </ol>
     */
    private Optional<Recipient> recipient(ReauthTarget target, long memberId, PendingRead read) {
        if (!MemberInputPolicy.isValidEmail(target.email())) {
            return Optional.empty();
        }
        if (target.emailVerified()) {
            return Optional.of(new Recipient(target.email(), false));
        }
        SocialProvider provider = socialProvider(read.provider());
        if (provider == null || !SUBJECT.matcher(read.subject()).matches()) {
            return Optional.empty();
        }
        String normalized = MemberInputPolicy.normalizeEmail(target.email());
        return guarded(
                        "provider email",
                        () -> members.findActiveLinkProviderEmail(memberId, provider.name(), read.subject()))
                .filter(providerEmail -> normalized.equals(MemberInputPolicy.normalizeEmail(providerEmail)))
                .map(providerEmail -> new Recipient(target.email(), true));
    }

    private static SocialProvider socialProvider(String name) {
        for (SocialProvider candidate : SocialProvider.values()) {
            if (candidate.name().equals(name)) {
                return candidate;
            }
        }
        return null;
    }

    /** @param viaProviderEmail {@code email_verified_at} 없이 가입 때 제공자가 검증한 주소로 보내는 경우 */
    private record Recipient(String email, boolean viaProviderEmail) {

        @Override
        public String toString() {
            return "Recipient[viaProviderEmail=" + viaProviderEmail + "]";
        }
    }

    /** 이 확인 기록·회원·서버 저장 이메일·코드에 묶인 값. 다른 기록·회원·주소로는 같은 코드가 맞지 않는다. */
    private String codeMac(String pendingToken, long memberId, String email, String code) {
        String input = WithdrawalReauthStore.pendingHash(pendingToken) + ":" + memberId + ":" + email + ":" + code;
        return HexFormat.of().formatHex(hmac(codeKey, input));
    }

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

    private static BusinessException unavailable(String reason) {
        log.warn("withdrawal reauth email fallback unavailable. reason={}", reason);
        return new BusinessException(ErrorCode.REAUTH_UNAVAILABLE);
    }

    private static <T> T guarded(String step, Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException | TransactionException e) {
            log.error(
                    "withdrawal reauth lookup failed. step={} cause={}",
                    step,
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    private static String value(Map<String, String[]> parameters, String name) {
        String[] values = parameters.get(name);
        return values == null ? null : values[0];
    }

    /** 이 브라우저의 시도로 확인되지 않은 콜백. 진행 중인 시도의 쿠키를 건드리지 않는다. */
    private static Callback rejected(SocialProvider provider, String reason) {
        log.warn("withdrawal reauth callback rejected. provider={} reason={}", provider, reason);
        return new Callback(Status.FAILED, null, false);
    }

    private static Callback failed(SocialProvider provider, String reason) {
        log.warn("withdrawal reauth callback failed. provider={} reason={}", provider, reason);
        return new Callback(Status.FAILED, null, true);
    }

    /** API v2 M-16 콜백 상태. FE URL에는 이 이름만 들어간다. */
    public enum Status {
        SUCCESS,
        NEED_EMAIL_CODE,
        FAILED
    }

    /** 제공자로 보낼 위치와 브라우저에 심을 값. */
    public record Start(URI authorizationUrl, String browserToken) {

        @Override
        public String toString() {
            return "Start[]";
        }
    }

    /**
     * @param pendingToken {@code SUCCESS}·{@code NEED_EMAIL_CODE}일 때만 있는 확인 쿠키 원문
     * @param attemptConsumed 이 브라우저의 시도를 소비했다. 참일 때만 시작 쿠키를 지운다
     */
    public record Callback(Status status, String pendingToken, boolean attemptConsumed) {

        @Override
        public String toString() {
            return "Callback[status=" + status + "]";
        }
    }

    /** M-17 응답. 증명은 본문으로만 한 번 내보낸다. */
    public record Proof(String reauthToken, long expiresIn) {

        @Override
        public String toString() {
            return "Proof[expiresIn=" + expiresIn + "]";
        }
    }
}
