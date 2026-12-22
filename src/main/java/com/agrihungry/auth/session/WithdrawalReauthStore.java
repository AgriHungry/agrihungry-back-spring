package com.agrihungry.auth.session;

import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.oauth.ProviderTokenCustody;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 소셜 탈퇴 재인증(M-15 → M-16 → M-18 → M-17 → M-6)의 짧은 수명·일회용 서버 기록. 로그인 state({@link OAuthStateStore})·가입 증명과 키 공간을 나눈다.
 *
 * <ul>
 *   <li>{@code auth:withdrawal-reauth:state:<state 해시>} HASH: provider, browser(시작 쿠키 해시), member, sid, authVersion, nonce,
 *       verifier(PKCE), requestedAt(epoch 초), expiresAt. M-15가 만들고 M-16이 한 번 소비한다.
 *   <li>{@code auth:withdrawal-reauth:pending:<확인 쿠키 해시>} HASH: member, sid, authVersion, provider, subject, email(메일 확인 필요
 *       '1'), expiresAt, (선택) tokenCipher·tokenReceivedAt. 메일 확인 발급은 같은 HASH의 codeId·codeMac·codeExpiresAt·failCount·resendAt이다.
 *       M-16이 만들고 M-17이 소비한다.
 *   <li>{@code auth:withdrawal-reauth:proof:<reauthToken 해시>} HASH: member, sid, authVersion, provider, subject, expiresAt, (선택)
 *       tokenCipher·tokenReceivedAt. M-17이 확인 기록을 소비하면서 같은 스크립트에서 만들고 M-6이 한 번 소비한다.
 * </ul>
 *
 * (선택) 필드는 폐기 token 캡처(SCRUM-27 3단계, {@code app.oauth.revocation.worker.enabled})가 켜져 있을 때만 있다: 같은 회원·제공자 AAD로 암호화한 제공자
 * access token 봉투와 서버 수령 시각(epoch ms). 원문 token은 저장하지 않는다. 필드가 없는 기록(꺼짐·이전 기록)도 그대로 받고 token 없는 기록으로 다룬다.
 *
 * 모든 기록은 시작한 회원·세션(sid)·{@code auth_version}에 묶이며, 읽기·소비 스크립트가 셋을 함께 대조한다. 다르면 기록을 남겨 두어 다른 세션이 남의 기록을 태우지 못하게
 * 한다. state·쿠키·증명 원문과 코드 원문은 저장하지 않는다(키는 SHA-256, 코드는 호출자가 만든 HMAC). sid는 세션 키 이름과 같은 값으로, 서명된 access token 없이는 쓸 수
 * 없다. 만료는 주입한 {@code Clock}으로 판정하고 Redis TTL은 정리용 상한이다. 저장소 오류·결과 없음은 503 {@code AUTH_STATE_UNAVAILABLE}이며 통과시키지 않는다.
 */
@Slf4j
@Component
public class WithdrawalReauthStore {

    /** [잠정] 제공자 화면에서 재인증을 마치는 시간. 로그인 state와 같다. */
    public static final Duration STATE_TTL = Duration.ofMinutes(10);

    /** [잠정] 콜백 뒤 M-17(메일 확인이면 M-18 포함)까지의 시간. 코드 만료는 이 값을 넘지 않는다. */
    public static final Duration PENDING_TTL = Duration.ofMinutes(10);

    /** [잠정, 로컬 기본값] M-6에 쓸 {@code reauthToken} 수명(API v2는 ‘짧은 유효기간’만 정한다). */
    public static final Duration PROOF_TTL = Duration.ofMinutes(5);

    /** [잠정, D07 재설정 값을 별도 이름 공간으로] 메일 코드 최대 유효 시간. 확인 기록 만료를 넘지 않게 자른다. */
    public static final Duration CODE_TTL = Duration.ofMinutes(5);

    /** [잠정] 발급 하나당 M-17 코드 실패 한도. 닿으면 그 발급은 어떤 입력과도 맞지 않는다. */
    public static final int MAX_CODE_FAILURES = 5;

    /** [잠정] 같은 확인 기록의 M-18 재발송 간격. */
    public static final Duration RESEND_INTERVAL = Duration.ofSeconds(60);

    private static final String PREFIX = "auth:withdrawal-reauth:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern RECEIVED_AT = Pattern.compile("[1-9][0-9]{0,14}");

    /** KEYS: state. ARGV: provider, browser, member, sid, authVersion, nonce, verifier, requestedAt, expiresAt, ttl. */
    private static final String ISSUE_STATE = """
            redis.call('HSET', KEYS[1], 'provider', ARGV[1], 'browser', ARGV[2], 'member', ARGV[3], 'sid', ARGV[4],
              'authVersion', ARGV[5], 'nonce', ARGV[6], 'verifier', ARGV[7], 'requestedAt', ARGV[8], 'expiresAt', ARGV[9])
            redis.call('EXPIRE', KEYS[1], ARGV[10])
            return 1
            """;

    /**
     * KEYS: state. ARGV: provider, browser, now. 일치하면 삭제하고 member, sid, authVersion, nonce, verifier, requestedAt. 제공자·브라우저가 다르면
     * 남겨 두고 빈 목록, 만료면 지우고 빈 목록.
     */
    private static final String CONSUME_STATE = """
            local v = redis.call('HMGET', KEYS[1], 'provider', 'browser', 'expiresAt', 'member', 'sid', 'authVersion',
              'nonce', 'verifier', 'requestedAt')
            if not v[1] then return {} end
            if tonumber(v[3]) <= tonumber(ARGV[3]) then
              redis.call('DEL', KEYS[1])
              return {}
            end
            if v[1] ~= ARGV[1] or v[2] ~= ARGV[2] then return {} end
            redis.call('DEL', KEYS[1])
            return {v[4], v[5], v[6], v[7], v[8], v[9]}
            """;

    /**
     * KEYS: pending. ARGV: member, sid, authVersion, provider, subject, email('0'|'1'), expiresAt, ttl, tokenCipher, tokenReceivedAt.
     * 마지막 두 값은 폐기 token 캡처가 켜져 있고 보관할 token이 있을 때만 비어 있지 않으며, 비어 있으면 필드를 만들지 않는다(이전 기록과 같은 모양).
     */
    private static final String ISSUE_PENDING = """
            redis.call('HSET', KEYS[1], 'member', ARGV[1], 'sid', ARGV[2], 'authVersion', ARGV[3], 'provider', ARGV[4],
              'subject', ARGV[5], 'email', ARGV[6], 'expiresAt', ARGV[7])
            if ARGV[9] ~= '' and ARGV[10] ~= '' then
              redis.call('HSET', KEYS[1], 'tokenCipher', ARGV[9], 'tokenReceivedAt', ARGV[10])
            end
            redis.call('EXPIRE', KEYS[1], ARGV[8])
            return 1
            """;

    /**
     * KEYS: pending. ARGV: now, member, sid, authVersion. {-1} 없음·만료, {-2} 다른 회원·세션·버전(남겨 둔다), {1, email, codeId, resendAt,
     * provider, subject} 사용 가능.
     */
    private static final String READ_PENDING = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'member', 'sid', 'authVersion', 'email', 'codeId', 'resendAt', 'provider', 'subject')
            if not p[1] then return {-1} end
            if tonumber(p[1]) <= tonumber(ARGV[1]) then
              redis.call('DEL', KEYS[1])
              return {-1}
            end
            if p[2] ~= ARGV[2] or p[3] ~= ARGV[3] or p[4] ~= ARGV[4] then return {-2} end
            return {1, p[5], p[6] or '', p[7] or '0', p[8] or '', p[9] or ''}
            """;

    /**
     * KEYS: pending. ARGV: now, member, sid, authVersion, codeId, codeMac, codeTtlMillis, resendMillis. 메일 확인이 필요한 기록에만 새 발급을
     * 저장한다(이전 발급·실패 횟수 덮어쓰기). {0, 코드 만료 시각} 저장, {-1,0} 없음·만료, {-2,0} 바인딩 불일치, {-3,0} 메일 확인이 필요 없음, {1, 남은 ms}
     * 재발송 간격 안(아무것도 바꾸지 않는다).
     */
    private static final String SAVE_CODE = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'member', 'sid', 'authVersion', 'email', 'resendAt')
            if not p[1] then return {-1, 0} end
            local now = tonumber(ARGV[1])
            local expiresAt = tonumber(p[1])
            if expiresAt <= now then
              redis.call('DEL', KEYS[1])
              return {-1, 0}
            end
            if p[2] ~= ARGV[2] or p[3] ~= ARGV[3] or p[4] ~= ARGV[4] then return {-2, 0} end
            if p[5] ~= '1' then return {-3, 0} end
            local wait = tonumber(p[6] or '0') - now
            if wait > 0 then return {1, wait} end
            local codeExpiresAt = math.min(now + tonumber(ARGV[7]), expiresAt)
            redis.call('HSET', KEYS[1], 'codeId', ARGV[5], 'codeMac', ARGV[6], 'codeExpiresAt', codeExpiresAt,
              'failCount', '0', 'resendAt', now + tonumber(ARGV[8]))
            return {0, codeExpiresAt}
            """;

    /** KEYS: pending. ARGV: codeId. 저장된 발급이 그 발급일 때만 무효로 바꾸고 재발송 간격을 푼다. */
    private static final String REVOKE_CODE = """
            if redis.call('HGET', KEYS[1], 'codeId') ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[1], 'codeMac', 'revoked', 'resendAt', '0')
            return 1
            """;

    /**
     * KEYS: pending, proof. ARGV: now, member, sid, authVersion, codeMac(OAuth 확인이면 빈 값), codeId, maxFailures, proofExpiresAt, proofTtl.
     * 확인 기록을 소비하고 같은 스크립트에서 일회용 증명을 만든다. 결과 {상태, 값}: 1 발급, -1 없음·만료, -2 바인딩 불일치(남김), -3 실패 한도 소진(값: 다음
     * 발급까지 ms), -4 코드 만료, -5 메일 확인이 필요한데 코드 없음, -6 메일 확인이 필요 없는데 코드 있음, 0 불일치·발급 없음·무효·읽은 뒤 다른 발급으로 바뀜. 불일치만
     * 실패 횟수를 올린다. 폐기 token 필드(tokenCipher·tokenReceivedAt)는 둘 다 있을 때만 그대로 증명으로 옮긴다(값·수령 시각을 바꾸지 않는다). 없는 이전 기록은 token
     * 없는 증명이 된다. 증명 수명은 늘리지 않는다. 결과 목록의 모양은 바뀌지 않았다.
     */
    private static final String ISSUE_PROOF = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'member', 'sid', 'authVersion', 'email', 'codeMac',
              'codeExpiresAt', 'codeId', 'resendAt', 'provider', 'subject', 'tokenCipher', 'tokenReceivedAt')
            if not p[1] then return {-1, 0} end
            local now = tonumber(ARGV[1])
            if tonumber(p[1]) <= now then
              redis.call('DEL', KEYS[1])
              return {-1, 0}
            end
            if p[2] ~= ARGV[2] or p[3] ~= ARGV[3] or p[4] ~= ARGV[4] then return {-2, 0} end
            if p[5] == '1' then
              if ARGV[5] == '' then return {-5, 0} end
              if not p[6] or p[8] ~= ARGV[6] then return {0, 0} end
              local wait = tonumber(p[9] or '0') - now
              if p[6] == 'locked' then return {-3, wait} end
              if p[6] == 'revoked' then return {0, 0} end
              if now >= tonumber(p[7]) then return {-4, 0} end
              if p[6] ~= ARGV[5] then
                if redis.call('HINCRBY', KEYS[1], 'failCount', 1) >= tonumber(ARGV[7]) then
                  redis.call('HSET', KEYS[1], 'codeMac', 'locked')
                  return {-3, wait}
                end
                return {0, 0}
              end
            elseif ARGV[5] ~= '' then
              return {-6, 0}
            end
            redis.call('DEL', KEYS[1])
            redis.call('HSET', KEYS[2], 'member', p[2], 'sid', p[3], 'authVersion', p[4], 'provider', p[10],
              'subject', p[11], 'expiresAt', ARGV[8])
            if p[12] and p[13] then
              redis.call('HSET', KEYS[2], 'tokenCipher', p[12], 'tokenReceivedAt', p[13])
            end
            redis.call('EXPIRE', KEYS[2], ARGV[9])
            return {1, 0}
            """;

    /**
     * KEYS: proof. ARGV: now, member, sid, authVersion. 일치하면 삭제하고 {provider, subject, tokenCipher, tokenReceivedAt}(token 필드가 없는
     * 기록은 빈 문자열. Lua 표에 nil을 넣으면 목록이 잘리므로 빈 값으로 채운다). 없음·만료면 빈 목록(만료는 지운다). 다른 회원·세션·버전이면 남겨 두고 빈 목록.
     */
    private static final String CONSUME_PROOF = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'member', 'sid', 'authVersion', 'provider', 'subject',
              'tokenCipher', 'tokenReceivedAt')
            if not p[1] then return {} end
            if tonumber(p[1]) <= tonumber(ARGV[1]) then
              redis.call('DEL', KEYS[1])
              return {}
            end
            if p[2] ~= ARGV[2] or p[3] ~= ARGV[3] or p[4] ~= ARGV[4] then return {} end
            redis.call('DEL', KEYS[1])
            return {p[5], p[6], p[7] or '', p[8] or ''}
            """;

    private static final RedisScript<Long> ISSUE_STATE_SCRIPT = new DefaultRedisScript<>(ISSUE_STATE, Long.class);
    private static final RedisScript<Long> ISSUE_PENDING_SCRIPT = new DefaultRedisScript<>(ISSUE_PENDING, Long.class);
    private static final RedisScript<Long> REVOKE_CODE_SCRIPT = new DefaultRedisScript<>(REVOKE_CODE, Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CONSUME_STATE_SCRIPT = new DefaultRedisScript<>(CONSUME_STATE, List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> READ_PENDING_SCRIPT = new DefaultRedisScript<>(READ_PENDING, List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SAVE_CODE_SCRIPT = new DefaultRedisScript<>(SAVE_CODE, List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ISSUE_PROOF_SCRIPT = new DefaultRedisScript<>(ISSUE_PROOF, List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CONSUME_PROOF_SCRIPT = new DefaultRedisScript<>(CONSUME_PROOF, List.class);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public WithdrawalReauthStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    // ---- M-15 → M-16 ----

    /** 새 재인증 시도를 기록한다. state·브라우저 값·nonce·PKCE verifier는 서로 다른 256비트 난수다. 요청 시각은 초 단위로 내림해 둔다. */
    public Attempt issueState(SocialProvider provider, Binding binding) {
        Attempt attempt = new Attempt(newToken(), newToken(), newToken(), newToken());
        long now = clock.millis();
        execute(
                "issue-state",
                ISSUE_STATE_SCRIPT,
                List.of(key("state:", attempt.state())),
                provider.name(),
                RefreshTokenCodec.hash(attempt.browserToken()),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()),
                attempt.nonce(),
                attempt.codeVerifier(),
                Long.toString(Math.floorDiv(now, 1000L)),
                Long.toString(now + STATE_TTL.toMillis()),
                Long.toString(STATE_TTL.toSeconds()));
        return attempt;
    }

    /** state·브라우저 값·제공자가 모두 맞는 만료 전 시도를 한 번만 돌려준다. */
    public Optional<Grant> consumeState(SocialProvider provider, String state, String browserToken) {
        if (!wellFormed(state) || !wellFormed(browserToken)) {
            return Optional.empty();
        }
        List<?> found = execute(
                "consume-state",
                CONSUME_STATE_SCRIPT,
                List.of(key("state:", state)),
                provider.name(),
                RefreshTokenCodec.hash(browserToken),
                Long.toString(clock.millis()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Grant(
                    new Binding(
                            Long.parseLong(found.get(0).toString()),
                            found.get(1).toString(),
                            Integer.parseInt(found.get(2).toString())),
                    found.get(3).toString(),
                    found.get(4).toString(),
                    Long.parseLong(found.get(5).toString())));
        } catch (RuntimeException e) {
            log.error(
                    "withdrawal reauth state malformed. cause={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    // ---- M-16 → M-17·M-18 ----

    /**
     * 콜백에서 확인한 제공자 식별을 시작한 회원·세션에 묶어 기록한다. <b>호출 전제:</b> state를 소비했고 식별자가 이 회원의 활성 연결과 같다.
     *
     * @param emailRequired Google {@code auth_time}을 쓸 수 없어 메일 대체 확인이 남았는지
     * @return 확인 쿠키에 넣을 원문. 저장·로그에 남기지 않는다
     */
    public String issuePending(Binding binding, SocialProvider provider, String subject, boolean emailRequired) {
        return issuePending(binding, provider, subject, emailRequired, null);
    }

    /**
     * {@link #issuePending(Binding, SocialProvider, String, boolean)}에 폐기용 token 암호문·수령 시각을 더한다(SCRUM-27 3단계). 수명은 같다.
     *
     * @param custody 같은 회원·제공자로 암호화한 token. 캡처가 꺼져 있거나 보관할 token이 없으면 {@code null}(필드를 만들지 않는다)
     */
    public String issuePending(
            Binding binding,
            SocialProvider provider,
            String subject,
            boolean emailRequired,
            ProviderTokenCustody custody) {
        String token = newToken();
        execute(
                "issue-pending",
                ISSUE_PENDING_SCRIPT,
                List.of(key("pending:", token)),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()),
                provider.name(),
                subject,
                emailRequired ? "1" : "0",
                Long.toString(clock.millis() + PENDING_TTL.toMillis()),
                Long.toString(PENDING_TTL.toSeconds()),
                custody == null ? "" : custody.ciphertext(),
                custody == null ? "" : Long.toString(custody.tokenReceivedAt().toEpochMilli()));
        return token;
    }

    /** 소비하지 않고 읽는다. 결과만으로 증명을 발급하면 안 된다. */
    public PendingRead readPending(String pendingToken, Binding binding) {
        if (!wellFormed(pendingToken)) {
            return PendingRead.of(PendingStatus.MISSING);
        }
        List<?> result = execute(
                "read-pending",
                READ_PENDING_SCRIPT,
                List.of(key("pending:", pendingToken)),
                Long.toString(clock.millis()),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()));
        return switch ((int) number(result, 0)) {
            case 1 ->
                new PendingRead(
                        PendingStatus.FOUND,
                        "1".equals(text(result, 1)),
                        text(result, 2),
                        Long.parseLong(text(result, 3)),
                        text(result, 4),
                        text(result, 5));
            case -2 -> PendingRead.of(PendingStatus.OTHER_BINDING);
            default -> PendingRead.of(PendingStatus.MISSING);
        };
    }

    /** M-18. 메일 확인이 필요한 기록에 새 발급을 저장한다. 이전 발급은 덮어써져 무효다. */
    public CodeIssue saveCode(String pendingToken, Binding binding, String codeId, String codeMac) {
        if (!wellFormed(pendingToken)) {
            return CodeIssue.of(CodeIssue.Outcome.MISSING);
        }
        long now = clock.millis();
        List<?> result = execute(
                "save-code",
                SAVE_CODE_SCRIPT,
                List.of(key("pending:", pendingToken)),
                Long.toString(now),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()),
                codeId,
                codeMac,
                Long.toString(CODE_TTL.toMillis()),
                Long.toString(RESEND_INTERVAL.toMillis()));
        long value = number(result, 1);
        return switch ((int) number(result, 0)) {
            case 0 -> new CodeIssue(CodeIssue.Outcome.SAVED, seconds(value - now), 0);
            case 1 -> new CodeIssue(CodeIssue.Outcome.RESEND_TOO_SOON, 0, seconds(value));
            case -2 -> CodeIssue.of(CodeIssue.Outcome.OTHER_BINDING);
            case -3 -> CodeIssue.of(CodeIssue.Outcome.NOT_REQUIRED);
            default -> CodeIssue.of(CodeIssue.Outcome.MISSING);
        };
    }

    /** 전달되지 않은 것이 확실한 발급만 무효화한다. 기록과, 그 사이 새 발급은 건드리지 않는다. */
    public void revokeCode(String pendingToken, String codeId) {
        if (wellFormed(pendingToken)) {
            execute("revoke-code", REVOKE_CODE_SCRIPT, List.of(key("pending:", pendingToken)), codeId);
        }
    }

    /**
     * M-17. 확인 기록을 소비하고 일회용 {@code reauthToken}을 만든다(한 스크립트).
     *
     * @param codeMac OAuth에서 확인을 마친 기록이면 {@code null}. 메일 확인 기록이면 이 발급·회원 이메일·입력 코드에 묶인 HMAC
     * @param codeId 메일 확인 기록이면 읽을 때 본 발급 식별자. 그 사이 다른 발급으로 바뀌었으면 세지 않고 불일치다
     */
    public ProofIssue issueProof(String pendingToken, Binding binding, String codeMac, String codeId) {
        if (!wellFormed(pendingToken)) {
            return ProofIssue.of(ProofOutcome.MISSING);
        }
        String token = newToken();
        long now = clock.millis();
        List<?> result = execute(
                "issue-proof",
                ISSUE_PROOF_SCRIPT,
                List.of(key("pending:", pendingToken), key("proof:", token)),
                Long.toString(now),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()),
                codeMac == null ? "" : codeMac,
                codeId == null ? "" : codeId,
                Integer.toString(MAX_CODE_FAILURES),
                Long.toString(now + PROOF_TTL.toMillis()),
                Long.toString(PROOF_TTL.toSeconds()));
        return switch ((int) number(result, 0)) {
            case 1 -> new ProofIssue(ProofOutcome.ISSUED, token, PROOF_TTL.toSeconds(), 0);
            case -1 -> ProofIssue.of(ProofOutcome.MISSING);
            case -2 -> ProofIssue.of(ProofOutcome.OTHER_BINDING);
            case -3 -> new ProofIssue(ProofOutcome.LOCKED, null, 0, seconds(number(result, 1)));
            case -4 -> ProofIssue.of(ProofOutcome.CODE_EXPIRED);
            case -5 -> ProofIssue.of(ProofOutcome.CODE_REQUIRED);
            case -6 -> ProofIssue.of(ProofOutcome.CODE_NOT_EXPECTED);
            default -> ProofIssue.of(ProofOutcome.CODE_INVALID);
        };
    }

    // ---- M-6 ----

    /** 이 회원·세션·버전에 묶인 만료 전 증명을 한 번만 소비한다. 두 번째 호출·만료·형식 오류·다른 바인딩은 빈 값이다. */
    public Optional<ProvenIdentity> consumeProof(String reauthToken, Binding binding) {
        if (!wellFormed(reauthToken)) {
            return Optional.empty();
        }
        List<?> found = execute(
                "consume-proof",
                CONSUME_PROOF_SCRIPT,
                List.of(key("proof:", reauthToken)),
                Long.toString(clock.millis()),
                Long.toString(binding.memberId()),
                binding.sessionId(),
                Integer.toString(binding.authVersion()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ProvenIdentity(
                    SocialProvider.valueOf(found.get(0).toString()),
                    found.get(1).toString(),
                    custody(found)));
        } catch (RuntimeException e) {
            log.error(
                    "withdrawal reauth proof malformed. cause={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    /**
     * 소비한 증명의 폐기 token 필드. 둘 다 없으면(캡처 꺼짐·이전 기록) {@code null}. 형식이 틀리면 token 없는 증명으로 다룬다(탈퇴는 막지 않고, 호출자가 진단 기록을
     * 남긴다). 값은 로그에 남기지 않는다.
     */
    private static ProviderTokenCustody custody(List<?> found) {
        String ciphertext =
                found.size() > 2 && found.get(2) != null ? found.get(2).toString() : "";
        String receivedAt =
                found.size() > 3 && found.get(3) != null ? found.get(3).toString() : "";
        if (ciphertext.isEmpty() && receivedAt.isEmpty()) {
            return null;
        }
        long millis = RECEIVED_AT.matcher(receivedAt).matches() ? Long.parseLong(receivedAt) : 0;
        if (millis <= 0 || !ProviderTokenCipher.isEnvelope(ciphertext)) {
            log.warn("withdrawal reauth proof token custody malformed; ignored");
            return null;
        }
        return new ProviderTokenCustody(ciphertext, Instant.ofEpochMilli(millis));
    }

    /** 확인 쿠키 원문의 SHA-256. 메일 코드 HMAC을 이 확인 기록에 묶는 데 쓴다. */
    public static String pendingHash(String pendingToken) {
        return RefreshTokenCodec.hash(pendingToken);
    }

    private static boolean wellFormed(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    private String newToken() {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static String key(String kind, String token) {
        return PREFIX + kind + RefreshTokenCodec.hash(token);
    }

    private static long number(List<?> result, int index) {
        return Long.parseLong(text(result, index));
    }

    private static String text(List<?> result, int index) {
        if (result.size() <= index || result.get(index) == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return result.get(index).toString();
    }

    /** 남은 ms를 올림한 초. 최소 1. */
    private static long seconds(long millis) {
        return Math.max(1, Math.ceilDiv(millis, 1000L));
    }

    private <T> T execute(String operation, RedisScript<T> script, List<String> keys, String... args) {
        T result;
        try {
            result = redis.execute(script, keys, (Object[]) args);
        } catch (DataAccessException e) {
            log.error(
                    "withdrawal reauth store unavailable. op={} cause={}",
                    operation,
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result == null) {
            log.error("withdrawal reauth store returned no result. op={}", operation);
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return result;
    }

    /** 재인증을 시작한 회원·세션·인증 버전. 기록마다 같이 저장하고 대조한다. */
    public record Binding(long memberId, String sessionId, int authVersion) {

        @Override
        public String toString() {
            return "Binding[memberId=" + memberId + ", authVersion=" + authVersion + "]";
        }
    }

    /** 새 시도의 원문 값. 로그에 남기지 않는다. */
    public record Attempt(String state, String browserToken, String nonce, String codeVerifier) {

        @Override
        public String toString() {
            return "Attempt[]";
        }
    }

    /**
     * 소비한 시도.
     *
     * @param requestedAtSecond M-15 시각(epoch 초, 내림). Google {@code auth_time}이 이 값 이상이어야 새 로그인이다
     */
    public record Grant(Binding binding, String nonce, String codeVerifier, long requestedAtSecond) {

        @Override
        public String toString() {
            return "Grant[" + binding + "]";
        }
    }

    public enum PendingStatus {
        FOUND,
        MISSING,
        OTHER_BINDING
    }

    /**
     * @param emailRequired 메일 대체 확인이 남았는지
     * @param codeId 진행 중인 발급 식별자. 없으면 빈 값
     * @param resendAtMillis 다음 M-18을 받는 시각(epoch ms). 없으면 0
     * @param provider 이 확인 기록을 만든 M-16 제공자 이름. 없으면 빈 값
     * @param subject 이 확인 기록을 만든 M-16 식별자. 없으면 빈 값
     */
    public record PendingRead(
            PendingStatus status,
            boolean emailRequired,
            String codeId,
            long resendAtMillis,
            String provider,
            String subject) {

        static PendingRead of(PendingStatus status) {
            return new PendingRead(status, false, "", 0, "", "");
        }

        /** 식별자는 로그에 남기지 않는다. */
        @Override
        public String toString() {
            return "PendingRead[status=" + status + ", emailRequired=" + emailRequired + "]";
        }
    }

    /** M-18 저장 결과. {@code SAVED}면 코드가 실제로 유효한 남은 초(최소 1), {@code RESEND_TOO_SOON}이면 다음 발급까지 남은 초. */
    public record CodeIssue(Outcome outcome, long expiresInSeconds, long retryAfterSeconds) {

        static CodeIssue of(Outcome outcome) {
            return new CodeIssue(outcome, 0, 0);
        }

        public enum Outcome {
            SAVED,
            MISSING,
            OTHER_BINDING,
            NOT_REQUIRED,
            RESEND_TOO_SOON
        }
    }

    public enum ProofOutcome {
        ISSUED,
        MISSING,
        OTHER_BINDING,
        CODE_REQUIRED,
        CODE_NOT_EXPECTED,
        CODE_INVALID,
        CODE_EXPIRED,
        /** 이 발급의 실패 한도를 소진했다. 새 발급(M-18)만 가능하다. */
        LOCKED
    }

    /** M-17 결과. 증명 원문은 응답 본문으로만 내보낸다. */
    public record ProofIssue(ProofOutcome outcome, String reauthToken, long expiresInSeconds, long retryAfterSeconds) {

        static ProofIssue of(ProofOutcome outcome) {
            return new ProofIssue(outcome, null, 0, 0);
        }

        @Override
        public String toString() {
            return "ProofIssue[outcome=" + outcome + "]";
        }
    }

    /**
     * 소비한 증명이 가리키는 제공자 식별. 탈퇴 트랜잭션이 잠금 안에서 활성 연결과 다시 대조한다.
     *
     * @param custody 폐기용 token 암호문·수령 시각. 캡처가 꺼져 있었거나 이전 기록·형식 오류면 {@code null}
     */
    public record ProvenIdentity(SocialProvider provider, String subject, ProviderTokenCustody custody) {

        public ProvenIdentity(SocialProvider provider, String subject) {
            this(provider, subject, null);
        }

        @Override
        public String toString() {
            return "ProvenIdentity[provider=" + provider + ", custody=" + (custody != null) + "]";
        }
    }
}
