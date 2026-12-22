package com.agrihungry.auth.session;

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
 * 소셜 최초 가입의 일회용 가입 증명(A-8 → A-9, docs/db/member-auth.md ‘소셜 로그인 분기와 최초 가입’). 상태 변경은 Lua 스크립트 하나로 원자 실행한다. 만료는 주입한
 * {@code Clock}으로 판정하고 Redis TTL은 정리용이다.
 *
 * <ul>
 *   <li>{@code auth:social-signup:proof:<증명 해시>} HASH: provider, subject, email, expiresAt
 *   <li>이메일 확인 대기 증명(A-8 {@code NEED_EMAIL_VERIFICATION}, A-13·A-14): 위 필드에 {@code emailCheck=1}, 확인 전에는 {@code email}이 빈
 *       값이다. 진행 중인 발급은 같은 HASH의 codeId(발급마다 새 식별자), codeMac, codeEmail, codeExpiresAt(증명 만료 이하), failCount,
 *       resendAt이다. codeMac은 확인 성공 전 미전달 무효화면 {@code revoked}, 실패 한도 소진이면 {@code locked}로 바뀐다. A-14가 성공하면
 *       {@code email}에 코드를 보낸 주소를, {@code emailVerifiedAt}에 그 확인을 판정한 서버 시각(epoch ms, 스크립트에 넘긴 now)을 같은 스크립트에서
 *       넣고 발급 필드를 지운다. 확인은 한 번만 성공하므로 이 시각은 재발송·재시도·늦은 A-9로 바뀌지 않는다. 이 필드가 없는 증명(배포 전에 확인한 증명, 제공자
 *       검증 증명)은 확인 시각 없음으로 읽는다.
 * </ul>
 *
 * 증명 원문(256비트 난수)과 코드 원문은 저장하지 않는다(코드는 호출자가 만든 HMAC만). subject와 이메일은 계정을 만드는 데 필요해 수명 동안 값 그대로 둔다. 증명은
 * 값만으로 쓰는 bearer이므로 전달 수단(쿠키 등)의 보호는 호출자의 책임이다. 코드 발급·확인은 증명 키를 연장하지 않으며(TTL 유지), 없는 키를 되살리지 않는다. 저장소
 * 오류·결과 없음은 503 {@code AUTH_STATE_UNAVAILABLE}이며 통과시키지 않는다.
 */
@Slf4j
@Component
public class SocialSignupProofStore {

    /** [잠정] API v2는 ‘짧은 유효기간’만 정한다. 재설정 증명(D07)의 10분을 개발 기본값으로 둔다. 코드 발급·확인으로 연장하지 않는다. */
    public static final Duration PROOF_TTL = Duration.ofMinutes(10);

    /** [잠정, 팀 확인 전] A-13 코드 최대 유효 시간. D07 재설정 값(5분)을 로컬 기본값으로 두며, 증명 만료를 넘지 않게 자른다. */
    public static final Duration CODE_TTL = Duration.ofMinutes(5);

    /** [잠정, 팀 확인 전] 발급 하나당 A-14 실패 한도. 닿으면 그 코드는 무효다. */
    public static final int MAX_CODE_FAILURES = 5;

    /** [잠정, 팀 확인 전] 같은 가입 시도에서 A-13 재발송 간격. */
    public static final Duration RESEND_INTERVAL = Duration.ofSeconds(60);

    private static final String PREFIX = "auth:social-signup:proof:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    /** KEYS: proof. ARGV: provider, subject, email, expiresAtMillis, ttlSeconds, emailCheck('0'|'1'). */
    private static final String ISSUE = """
            redis.call('HSET', KEYS[1], 'provider', ARGV[1], 'subject', ARGV[2], 'email', ARGV[3],
              'expiresAt', ARGV[4], 'emailCheck', ARGV[6])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            return 1
            """;

    /**
     * KEYS: proof. ARGV: nowMillis, consume(1이면 삭제). 없거나 만료면 빈 목록, 있으면 provider, subject, email, emailCheck, codeEmail,
     * resendAt, codeId, emailVerifiedAt(없으면 빈 값). 이메일 확인을 마치지 않은 증명({@code email}이 빈 값)은 consume이어도 지우지 않는다.
     */
    private static final String READ = """
            local expiresAt = redis.call('HGET', KEYS[1], 'expiresAt')
            if not expiresAt then return {} end
            if tonumber(expiresAt) <= tonumber(ARGV[1]) then
              redis.call('DEL', KEYS[1])
              return {}
            end
            local p = redis.call('HMGET', KEYS[1], 'provider', 'subject', 'email', 'emailCheck', 'codeEmail', 'resendAt', 'codeId',
              'emailVerifiedAt')
            if ARGV[2] == '1' and p[3] ~= '' then redis.call('DEL', KEYS[1]) end
            return {p[1], p[2], p[3], p[4] or '0', p[5] or '', p[6] or '0', p[7] or '', p[8] or ''}
            """;

    /**
     * KEYS: proof. ARGV: now, codeId, codeMac, codeEmail, codeTtlMillis, resendMillis. 확인 대기 증명에만 새 발급을 저장한다(이전 발급·실패 횟수
     * 덮어쓰기). 코드 만료는 증명 만료를 넘지 않게 자르며 증명 TTL은 바꾸지 않는다. {0, 코드 만료 시각} 저장, {-1, 0} 없음·만료·확인 대기 아님·이미 확인됨,
     * {1, 남은 ms} 재발송 간격 안(아무것도 바꾸지 않는다).
     */
    private static final String SAVE_CODE = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'emailCheck', 'email', 'resendAt')
            if not p[1] then return {-1, 0} end
            local now = tonumber(ARGV[1])
            local proofExpiresAt = tonumber(p[1])
            if proofExpiresAt <= now then
              redis.call('DEL', KEYS[1])
              return {-1, 0}
            end
            if p[2] ~= '1' or p[3] ~= '' then return {-1, 0} end
            local wait = tonumber(p[4] or '0') - now
            if wait > 0 then return {1, wait} end
            local codeExpiresAt = math.min(now + tonumber(ARGV[5]), proofExpiresAt)
            redis.call('HSET', KEYS[1], 'codeId', ARGV[2], 'codeMac', ARGV[3], 'codeEmail', ARGV[4],
              'codeExpiresAt', codeExpiresAt, 'failCount', '0', 'resendAt', now + tonumber(ARGV[6]))
            return {0, codeExpiresAt}
            """;

    /**
     * KEYS: proof. ARGV: now, codeId, codeMac, maxFailures. 결과 {상태, 값}: 1 확인(email에 보낸 주소, emailVerifiedAt에 now 기록, 발급
     * 삭제), 0 불일치·발급 없음·무효·이미 확인됨·읽은 뒤 다른 발급으로 바뀜(세지 않음), -1 증명 없음·만료·확인 대기 아님, -2 코드 만료, -3 실패 한도 소진(값: 다음 발급까지 남은 ms). 불일치는 실패
     * 횟수를 올리고 한도에 닿은 시도부터 -3이며 그 발급은 어떤 입력과도 맞지 않는다.
     */
    private static final String VERIFY_CODE = """
            local p = redis.call('HMGET', KEYS[1], 'expiresAt', 'emailCheck', 'email', 'codeMac', 'codeEmail',
              'codeExpiresAt', 'codeId', 'resendAt')
            if not p[1] then return {-1, 0} end
            local now = tonumber(ARGV[1])
            if tonumber(p[1]) <= now then
              redis.call('DEL', KEYS[1])
              return {-1, 0}
            end
            if p[2] ~= '1' then return {-1, 0} end
            if p[3] ~= '' or not p[4] or p[7] ~= ARGV[2] then return {0, 0} end
            local wait = tonumber(p[8] or '0') - now
            if p[4] == 'locked' then return {-3, wait} end
            if p[4] == 'revoked' then return {0, 0} end
            if now >= tonumber(p[6]) then return {-2, 0} end
            if p[4] ~= ARGV[3] then
              if redis.call('HINCRBY', KEYS[1], 'failCount', 1) >= tonumber(ARGV[4]) then
                redis.call('HSET', KEYS[1], 'codeMac', 'locked')
                return {-3, wait}
              end
              return {0, 0}
            end
            redis.call('HSET', KEYS[1], 'email', p[5], 'emailVerifiedAt', ARGV[1])
            redis.call('HDEL', KEYS[1], 'codeId', 'codeMac', 'codeEmail', 'codeExpiresAt', 'failCount', 'resendAt')
            return {1, 0}
            """;

    /**
     * KEYS: proof. ARGV: codeId. 저장된 발급이 그 발급일 때만 무효로 바꾸고 재발송 간격을 푼다. 증명은 남긴다. 그 사이 새 발급·확인 결과·없는 키는 건드리지 않는다.
     */
    private static final String REVOKE_CODE = """
            if redis.call('HGET', KEYS[1], 'codeId') ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[1], 'codeMac', 'revoked', 'resendAt', '0')
            return 1
            """;

    private static final RedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>(ISSUE, Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SAVE_CODE_SCRIPT = new DefaultRedisScript<>(SAVE_CODE, List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> VERIFY_CODE_SCRIPT = new DefaultRedisScript<>(VERIFY_CODE, List.class);

    private static final RedisScript<Long> REVOKE_CODE_SCRIPT = new DefaultRedisScript<>(REVOKE_CODE, Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> READ_SCRIPT = new DefaultRedisScript<>(READ, List.class);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public SocialSignupProofStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /**
     * <b>호출 전제:</b> 서버가 검증한 제공자 식별 결과이며 이메일은 검증을 확인했고 정규화한 값이어야 한다.
     *
     * @return 증명 원문. 저장·로그에 남기지 않는다
     */
    public String issue(SocialProvider provider, String subject, String verifiedEmail) {
        return issue(provider, subject, verifiedEmail, false);
    }

    /**
     * 이메일 확인 대기 증명(A-8 {@code NEED_EMAIL_VERIFICATION}). 제공자가 준 미검증 이메일은 받지 않는다. A-14를 마치기 전에는 A-9에 쓸 수 없다.
     *
     * <p><b>호출 전제:</b> 서버가 검증한 제공자 식별 결과(provider, subject)여야 한다.
     *
     * @return 증명 원문. 저장·로그에 남기지 않는다
     */
    public String issuePendingEmail(SocialProvider provider, String subject) {
        return issue(provider, subject, "", true);
    }

    private String issue(SocialProvider provider, String subject, String email, boolean emailCheck) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        execute(
                "issue",
                ISSUE_SCRIPT,
                key(token),
                provider.name(),
                subject,
                email,
                Long.toString(clock.instant().plus(PROOF_TTL).toEpochMilli()),
                Long.toString(PROOF_TTL.toSeconds()),
                emailCheck ? "1" : "0");
        return token;
    }

    /** 소비하지 않고 읽는다. 입력 오류로 증명을 잃지 않게 검증을 먼저 할 때 쓴다. 이 결과만으로 계정을 만들면 안 된다. */
    public Optional<Proof> find(String token) {
        return read("find", token, false);
    }

    /**
     * 증명을 한 번만 소비한다. 두 번째 호출·만료·형식 오류는 빈 값. 이메일 확인을 마치지 않은 증명은 지우지 않고 {@link Proof#emailVerified()}가 거짓인 값을
     * 돌려준다(호출자는 계정을 만들면 안 된다).
     */
    public Optional<Proof> consume(String token) {
        return read("consume", token, true);
    }

    /**
     * A-13. 확인 대기 증명에 새 발급을 저장한다. 이전 발급은 덮어써져 무효가 된다. 코드 만료는 {@link #CODE_TTL}과 증명 만료 중 이른 쪽이다.
     *
     * @param codeId 발급마다 새로 만든 식별자. 확인·미전달 무효화가 이 발급만 가리키게 한다(코드 HMAC과 무관)
     * @param codeMac 증명·정규화 이메일·코드에 묶인 HMAC(코드 원문이 아니다)
     * @param normalizedEmail 코드를 보낼 주소. 확인에 성공하면 가입 이메일이 된다
     */
    public CodeIssue saveCode(String token, String codeId, String codeMac, String normalizedEmail) {
        if (!isWellFormed(token)) {
            return CodeIssue.rejected();
        }
        long now = clock.millis();
        List<?> result = execute(
                "save-code",
                SAVE_CODE_SCRIPT,
                key(token),
                Long.toString(now),
                codeId,
                codeMac,
                normalizedEmail,
                Long.toString(CODE_TTL.toMillis()),
                Long.toString(RESEND_INTERVAL.toMillis()));
        long status = number(result, 0);
        long value = number(result, 1);
        if (status == 0L) {
            return new CodeIssue(CodeIssue.Outcome.SAVED, seconds(value - now), 0);
        }
        if (status < 0L) {
            return CodeIssue.rejected();
        }
        return new CodeIssue(CodeIssue.Outcome.RESEND_TOO_SOON, 0, seconds(value));
    }

    /** A-14. {@code VERIFIED}면 증명에 그 발급의 주소를 확인된 가입 이메일로, 이 호출의 시계 시각을 확인 시각으로 함께 기록했다. */
    public VerifyResult verifyCode(String token, String codeId, String codeMac) {
        if (!isWellFormed(token)) {
            return new VerifyResult(Verification.PROOF_INVALID, 0);
        }
        List<?> result = execute(
                "verify-code",
                VERIFY_CODE_SCRIPT,
                key(token),
                Long.toString(clock.millis()),
                codeId,
                codeMac,
                Integer.toString(MAX_CODE_FAILURES));
        return switch ((int) number(result, 0)) {
            case 1 -> new VerifyResult(Verification.VERIFIED, 0);
            case -1 -> new VerifyResult(Verification.PROOF_INVALID, 0);
            case -2 -> new VerifyResult(Verification.EXPIRED, 0);
            case -3 -> new VerifyResult(Verification.LOCKED, seconds(number(result, 1)));
            default -> new VerifyResult(Verification.INVALID, 0);
        };
    }

    /** 전달되지 않은 것이 확실한 발급만 무효화한다. 증명과, 그 사이 새 발급·확인 결과는 건드리지 않는다. */
    public void revokeCode(String token, String codeId) {
        if (isWellFormed(token)) {
            execute("revoke-code", REVOKE_CODE_SCRIPT, key(token), codeId);
        }
    }

    private static long number(List<?> result, int index) {
        if (result.size() <= index) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return Long.parseLong(result.get(index).toString());
    }

    /** 남은 ms를 올림한 초. 최소 1. */
    private static long seconds(long millis) {
        return Math.max(1, Math.ceilDiv(millis, 1000L));
    }

    /** 증명 원문의 SHA-256. 코드 HMAC을 이 가입 시도에 묶는 데 쓴다. */
    public static String proofHash(String token) {
        return RefreshTokenCodec.hash(token);
    }

    private Optional<Proof> read(String operation, String token, boolean consume) {
        if (!isWellFormed(token)) {
            return Optional.empty();
        }
        List<?> found = execute(
                operation,
                READ_SCRIPT,
                key(token),
                Long.toString(clock.instant().toEpochMilli()),
                consume ? "1" : "0");
        if (found.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Proof(
                SocialProvider.valueOf(found.get(0).toString()),
                found.get(1).toString(),
                found.get(2).toString(),
                "1".equals(found.get(3).toString()),
                found.get(4).toString(),
                Long.parseLong(found.get(5).toString()),
                found.get(6).toString(),
                verifiedAt(found)));
    }

    /**
     * A-14가 기록한 확인 시각. 필드 없음·빈 값(배포 전에 확인한 증명)은 없음이다. 확인 대기 증명이 확인을 마친 경우에만 쓰며 제공자 검증 증명에는 두지 않는다.
     * 서버만 쓰는 값이 양의 epoch ms가 아니면 시각을 추정하지 않고 없음으로 둔다(가입은 막지 않는다).
     */
    private static Instant verifiedAt(List<?> found) {
        if (found.size() < 8
                || !"1".equals(found.get(3).toString())
                || found.get(2).toString().isEmpty()) {
            return null;
        }
        String raw = found.get(7).toString();
        if (raw.isEmpty()) {
            return null;
        }
        try {
            long millis = Long.parseLong(raw);
            if (millis > 0) {
                return Instant.ofEpochMilli(millis);
            }
        } catch (NumberFormatException ignored) {
            // 아래에서 기록한다.
        }
        log.warn("social signup proof has malformed emailVerifiedAt; treated as absent");
        return null;
    }

    private static boolean isWellFormed(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    private static String key(String token) {
        return PREFIX + proofHash(token);
    }

    private <T> T execute(String operation, RedisScript<T> script, String key, String... args) {
        T result;
        try {
            result = redis.execute(script, List.of(key), (Object[]) args);
        } catch (DataAccessException e) {
            log.error(
                    "social signup proof store unavailable. op={} cause={}",
                    operation,
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result == null) {
            log.error("social signup proof store returned no result. op={}", operation);
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return result;
    }

    /**
     * 증명이 가리키는 검증된 제공자 식별 결과.
     *
     * @param email 가입 이메일. 제공자가 검증한 주소이거나 A-14로 확인한 주소다. 확인 대기 증명이 확인 전이면 빈 값
     * @param emailCheck A-8 {@code NEED_EMAIL_VERIFICATION}에서 발급한 확인 대기 증명인지(제공자 이메일을 쓰지 않는다)
     * @param pendingCodeEmail 진행 중인 A-13 코드를 보낸 주소. 없으면 빈 값
     * @param resendAtMillis 다음 A-13을 받는 시각(epoch ms). 없으면 0
     * @param pendingCodeId 진행 중인 발급의 식별자. 없으면 빈 값
     * @param emailVerifiedAt A-14가 이 증명의 {@code email}을 확인한 서버 시각. 제공자 검증 증명·확인 전·이 필드를 기록하기 전에 확인한 증명이면
     *     {@code null}
     */
    public record Proof(
            SocialProvider provider,
            String subject,
            String email,
            boolean emailCheck,
            String pendingCodeEmail,
            long resendAtMillis,
            String pendingCodeId,
            Instant emailVerifiedAt) {

        /** A-9에 쓸 수 있는 이메일이 있는지. */
        public boolean emailVerified() {
            return !email.isEmpty();
        }

        @Override
        public String toString() {
            return "Proof[provider=" + provider + ", emailCheck=" + emailCheck + "]";
        }
    }

    /**
     * A-13 저장 결과.
     *
     * @param expiresInSeconds {@code SAVED}일 때 코드가 실제로 유효한 남은 초(증명 만료로 잘린 값, 최소 1)
     * @param retryAfterSeconds {@code RESEND_TOO_SOON}일 때 다음 발급까지 남은 초
     */
    public record CodeIssue(Outcome outcome, long expiresInSeconds, long retryAfterSeconds) {

        static CodeIssue rejected() {
            return new CodeIssue(Outcome.PROOF_INVALID, 0, 0);
        }

        public enum Outcome {
            SAVED,
            /** 증명 없음·만료·확인 대기 아님·이미 확인됨. */
            PROOF_INVALID,
            RESEND_TOO_SOON
        }
    }

    public enum Verification {
        VERIFIED,
        INVALID,
        EXPIRED,
        /** 이 발급의 실패 한도를 소진했다. 새 발급(A-13)만 가능하다. */
        LOCKED,
        PROOF_INVALID
    }

    /** @param retryAfterSeconds {@code LOCKED}일 때 다음 발급까지 남은 초(최소 1) */
    public record VerifyResult(Verification verification, long retryAfterSeconds) {}
}
