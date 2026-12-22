package com.agrihungry.auth.session;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 재설정 코드·증명의 Redis 상태(docs/db/member-auth.md §3.11). 상태 변경은 Lua 스크립트 하나로 원자 실행한다. 만료는 주입한 {@code Clock}으로 판정하고
 * Redis TTL은 정리용이다. 코드 원문·증명 원문·이메일 원문은 저장하지 않는다(호출자가 해시·HMAC만 넘긴다).
 *
 * <ul>
 *   <li>{@code auth:pwreset:code:<이메일 해시>} HASH: codeMac, memberId, authVersion, issuedAt, expiresAt, failCount
 *   <li>{@code auth:pwreset:proof:<증명 해시>} HASH: memberId, authVersion, expiresAt
 * </ul>
 *
 * 저장소 오류·결과 없음은 503 {@code AUTH_STATE_UNAVAILABLE}이며 통과시키지 않는다.
 */
@Slf4j
@Component
public class PasswordResetStore {

    public static final Duration CODE_TTL = Duration.ofMinutes(5);
    public static final Duration PROOF_TTL = Duration.ofMinutes(10);
    public static final int MAX_FAILURES = 5;

    /** 만료한 코드를 {@code RESET_CODE_EXPIRED}로 구분할 수 있도록 키를 남겨 두는 기간(발급 기준). */
    private static final Duration CODE_RETENTION = Duration.ofMinutes(10);

    private static final String CODE_PREFIX = "auth:pwreset:code:";
    private static final String PROOF_PREFIX = "auth:pwreset:proof:";

    /**
     * KEYS: code. ARGV: codeMac, memberId, authVersion, issuedAt, expiresAt, ttlSeconds. 이전 코드를 덮어쓴다(실패 횟수 0). 더 나중에 발급된 코드가 이미 있으면
     * 0.
     */
    private static final String SAVE = """
            if tonumber(redis.call('HGET', KEYS[1], 'issuedAt') or '0') > tonumber(ARGV[4]) then return 0 end
            redis.call('DEL', KEYS[1])
            redis.call('HSET', KEYS[1], 'codeMac', ARGV[1], 'memberId', ARGV[2], 'authVersion', ARGV[3],
              'issuedAt', ARGV[4], 'expiresAt', ARGV[5], 'failCount', '0')
            redis.call('EXPIRE', KEYS[1], ARGV[6])
            return 1
            """;

    /**
     * KEYS: code, proof. ARGV: codeMac, now, maxFailures, proofExpiresAt, proofTtlSeconds. 일치하면 증명을 만들고 코드를 지운 뒤 1. 만료는 -1(입력값과 무관).
     * 불일치는 0이며 실패 횟수를 올리고 한도에 닿으면 코드를 지운다.
     */
    private static final String VERIFY = """
            local c = redis.call('HMGET', KEYS[1], 'codeMac', 'expiresAt', 'memberId', 'authVersion')
            if not c[1] then return 0 end
            if tonumber(ARGV[2]) >= tonumber(c[2]) then return -1 end
            if c[1] ~= ARGV[1] then
              if redis.call('HINCRBY', KEYS[1], 'failCount', 1) >= tonumber(ARGV[3]) then redis.call('DEL', KEYS[1]) end
              return 0
            end
            redis.call('HSET', KEYS[2], 'memberId', c[3], 'authVersion', c[4], 'expiresAt', ARGV[4])
            redis.call('EXPIRE', KEYS[2], ARGV[5])
            redis.call('DEL', KEYS[1])
            return 1
            """;

    /**
     * KEYS: code. ARGV: codeMac. 저장된 코드가 그 발급일 때만 어떤 입력과도 일치하지 않게 바꾼다. 키·만료·실패 횟수는 남겨, 대상이 아닌 이메일의 상태와 구분되지 않게
     * 한다.
     */
    private static final String REVOKE = """
            if redis.call('HGET', KEYS[1], 'codeMac') ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[1], 'codeMac', 'revoked')
            return 1
            """;

    /** KEYS: proof. ARGV: now. 읽고 지운다. 없거나 만료면 빈 목록. */
    private static final String CONSUME = """
            local p = redis.call('HMGET', KEYS[1], 'memberId', 'authVersion', 'expiresAt')
            if not p[1] then return {} end
            redis.call('DEL', KEYS[1])
            if tonumber(ARGV[1]) >= tonumber(p[3]) then return {} end
            return {p[1], p[2]}
            """;

    private static final RedisScript<Long> SAVE_SCRIPT = new DefaultRedisScript<>(SAVE, Long.class);
    private static final RedisScript<Long> VERIFY_SCRIPT = new DefaultRedisScript<>(VERIFY, Long.class);

    private static final RedisScript<Long> REVOKE_SCRIPT = new DefaultRedisScript<>(REVOKE, Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CONSUME_SCRIPT = new DefaultRedisScript<>(CONSUME, List.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    public PasswordResetStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** 증명이 가리키는 회원과, 코드 발급 시점의 {@code auth_version}. */
    public record Proof(long memberId, int authVersion) {}

    /** @return 저장했으면 참. 더 나중에 발급된 코드가 있어 버렸으면 거짓(이 코드는 보내면 안 된다) */
    public boolean saveCode(String emailHash, String codeMac, long memberId, int authVersion) {
        Instant now = clock.instant();
        Long result = execute(
                "save",
                SAVE_SCRIPT,
                List.of(CODE_PREFIX + emailHash),
                codeMac,
                Long.toString(memberId),
                Integer.toString(authVersion),
                Long.toString(now.toEpochMilli()),
                Long.toString(now.plus(CODE_TTL).toEpochMilli()),
                Long.toString(CODE_RETENTION.toSeconds()));
        return result == 1L;
    }

    public enum Verification {
        VERIFIED,
        INVALID,
        EXPIRED
    }

    /** {@code VERIFIED}면 {@code proofHash} 증명을 만들었다. */
    public Verification verifyCode(String emailHash, String codeMac, String proofHash) {
        Instant now = clock.instant();
        Long result = execute(
                "verify",
                VERIFY_SCRIPT,
                List.of(CODE_PREFIX + emailHash, PROOF_PREFIX + proofHash),
                codeMac,
                Long.toString(now.toEpochMilli()),
                Integer.toString(MAX_FAILURES),
                Long.toString(now.plus(PROOF_TTL).toEpochMilli()),
                Long.toString(PROOF_TTL.toSeconds()));
        if (result == 1L) {
            return Verification.VERIFIED;
        }
        return result == -1L ? Verification.EXPIRED : Verification.INVALID;
    }

    /** 전달되지 않은 것이 확실한 발급만 무효화한다. 그 사이 저장된 새 코드는 건드리지 않는다. */
    public void revokeCode(String emailHash, String codeMac) {
        execute("revoke", REVOKE_SCRIPT, List.of(CODE_PREFIX + emailHash), codeMac);
    }

    /** 증명을 한 번만 소비한다. 두 번째 호출·만료는 빈 값. */
    public Optional<Proof> consumeProof(String proofHash) {
        List<?> found = execute(
                "consume",
                CONSUME_SCRIPT,
                List.of(PROOF_PREFIX + proofHash),
                Long.toString(clock.instant().toEpochMilli()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Proof(
                Long.parseLong(found.get(0).toString()),
                Integer.parseInt(found.get(1).toString())));
    }

    private <T> T execute(String operation, RedisScript<T> script, List<String> keys, String... args) {
        T result;
        try {
            result = redis.execute(script, keys, (Object[]) args);
        } catch (DataAccessException e) {
            log.error(
                    "password reset store unavailable. op={} cause={}",
                    operation,
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return result;
    }
}
