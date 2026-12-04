package com.agrihungry.auth.session;

import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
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
 * 소셜 최초 가입의 일회용 가입 증명(A-8 {@code NEED_PROFILE} → A-9, docs/db/member-auth.md ‘소셜 로그인 분기와 최초 가입’). 상태 변경은 Lua 스크립트 하나로 원자 실행한다. 만료는 주입한 {@code Clock}으로
 * 판정하고 Redis TTL은 정리용이다.
 *
 * <ul>
 *   <li>{@code auth:social-signup:proof:<증명 해시>} HASH: provider, subject, email, expiresAt
 * </ul>
 *
 * 증명 원문(256비트 난수)은 저장하지 않는다. subject와 이메일은 계정을 만드는 데 필요해 수명 동안 값 그대로 둔다. 증명은 값만으로 쓰는 bearer이므로 전달
 * 수단(쿠키 등)의 보호는 호출자의 책임이다. 저장소 오류·결과 없음은 503 {@code AUTH_STATE_UNAVAILABLE}이며 통과시키지 않는다.
 */
@Slf4j
@Component
public class SocialSignupProofStore {

    /** [잠정] API v2는 ‘짧은 유효기간’만 정한다. 재설정 증명(D07)의 10분을 개발 기본값으로 둔다. */
    public static final Duration PROOF_TTL = Duration.ofMinutes(10);

    private static final String PREFIX = "auth:social-signup:proof:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    /** KEYS: proof. ARGV: provider, subject, email, expiresAtMillis, ttlSeconds. */
    private static final String ISSUE = """
            redis.call('HSET', KEYS[1], 'provider', ARGV[1], 'subject', ARGV[2], 'email', ARGV[3], 'expiresAt', ARGV[4])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            return 1
            """;

    /** KEYS: proof. ARGV: nowMillis, consume(1이면 삭제). 없거나 만료면 빈 목록, 있으면 provider, subject, email. */
    private static final String READ = """
            local expiresAt = redis.call('HGET', KEYS[1], 'expiresAt')
            if not expiresAt then return {} end
            if tonumber(expiresAt) <= tonumber(ARGV[1]) then
              redis.call('DEL', KEYS[1])
              return {}
            end
            local proof = redis.call('HMGET', KEYS[1], 'provider', 'subject', 'email')
            if ARGV[2] == '1' then redis.call('DEL', KEYS[1]) end
            return proof
            """;

    private static final RedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>(ISSUE, Long.class);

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
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        execute(
                "issue",
                ISSUE_SCRIPT,
                key(token),
                provider.name(),
                subject,
                verifiedEmail,
                Long.toString(clock.instant().plus(PROOF_TTL).toEpochMilli()),
                Long.toString(PROOF_TTL.toSeconds()));
        return token;
    }

    /** 소비하지 않고 읽는다. 입력 오류로 증명을 잃지 않게 검증을 먼저 할 때 쓴다. 이 결과만으로 계정을 만들면 안 된다. */
    public Optional<Proof> find(String token) {
        return read("find", token, false);
    }

    /** 증명을 한 번만 소비한다. 두 번째 호출·만료·형식 오류는 빈 값. */
    public Optional<Proof> consume(String token) {
        return read("consume", token, true);
    }

    private Optional<Proof> read(String operation, String token, boolean consume) {
        if (token == null || !TOKEN.matcher(token).matches()) {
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
                found.get(2).toString()));
    }

    private static String key(String token) {
        return PREFIX + RefreshTokenCodec.hash(token);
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

    /** 증명이 가리키는 검증된 제공자 식별 결과. */
    public record Proof(SocialProvider provider, String subject, String email) {

        @Override
        public String toString() {
            return "Proof[provider=" + provider + "]";
        }
    }
}
