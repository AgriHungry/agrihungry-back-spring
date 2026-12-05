package com.agrihungry.auth.session;

import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
 * 소셜 로그인 시도(A-7 → A-8)의 짧은 수명·일회용 서버 기록. 브라우저(쿠키의 난수)와 제공자에 묶는다.
 *
 * <ul>
 *   <li>{@code auth:oauth:state:<state 해시>} HASH: provider, browser(쿠키 값 해시), nonce, verifier(PKCE), expiresAt
 * </ul>
 *
 * 확인과 소비는 Lua 한 번이다. 제공자나 브라우저가 다르면 기록을 남겨 두어, state만 아는 쪽이 남의 시도를 태우지 못하게 한다. 만료는 주입한 {@code Clock}으로 판정하고
 * Redis TTL은 정리용이다. 저장소 오류·결과 없음은 503 {@code AUTH_STATE_UNAVAILABLE}이며 통과시키지 않는다.
 */
@Slf4j
@Component
public class OAuthStateStore {

    /** [잠정] 제공자 화면에서 로그인·동의를 마치는 시간. */
    public static final Duration STATE_TTL = Duration.ofMinutes(10);

    private static final String PREFIX = "auth:oauth:state:";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    /** KEYS: state. ARGV: provider, browserHash, nonce, verifier, expiresAtMillis, ttlSeconds. */
    private static final String ISSUE = """
            redis.call('HSET', KEYS[1], 'provider', ARGV[1], 'browser', ARGV[2], 'nonce', ARGV[3], 'verifier', ARGV[4],
              'expiresAt', ARGV[5])
            redis.call('EXPIRE', KEYS[1], ARGV[6])
            return 1
            """;

    /** KEYS: state. ARGV: provider, browserHash, nowMillis. 일치하면 삭제하고 nonce, verifier. 아니면 빈 목록. */
    private static final String CONSUME = """
            local v = redis.call('HMGET', KEYS[1], 'provider', 'browser', 'expiresAt', 'nonce', 'verifier')
            if not v[1] then return {} end
            if tonumber(v[3]) <= tonumber(ARGV[3]) then
              redis.call('DEL', KEYS[1])
              return {}
            end
            if v[1] ~= ARGV[1] or v[2] ~= ARGV[2] then return {} end
            redis.call('DEL', KEYS[1])
            return {v[4], v[5]}
            """;

    private static final RedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>(ISSUE, Long.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CONSUME_SCRIPT = new DefaultRedisScript<>(CONSUME, List.class);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public OAuthStateStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** 새 시도를 기록한다. 시도마다 state·브라우저 값·nonce·PKCE verifier는 서로 다른 256비트 난수다. */
    public Attempt issue(SocialProvider provider) {
        Attempt attempt = new Attempt(newToken(), newToken(), newToken(), newToken());
        execute(
                "issue",
                ISSUE_SCRIPT,
                key(attempt.state()),
                provider.name(),
                RefreshTokenCodec.hash(attempt.browserToken()),
                attempt.nonce(),
                attempt.codeVerifier(),
                Long.toString(clock.instant().plus(STATE_TTL).toEpochMilli()),
                Long.toString(STATE_TTL.toSeconds()));
        return attempt;
    }

    /** state·브라우저 값·제공자가 모두 맞는 만료 전 기록을 한 번만 돌려준다. */
    public Optional<Grant> consume(SocialProvider provider, String state, String browserToken) {
        if (!wellFormed(state) || !wellFormed(browserToken)) {
            return Optional.empty();
        }
        List<?> found = execute(
                "consume",
                CONSUME_SCRIPT,
                key(state),
                provider.name(),
                RefreshTokenCodec.hash(browserToken),
                Long.toString(clock.instant().toEpochMilli()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Grant(found.get(0).toString(), found.get(1).toString()));
    }

    /** PKCE S256 challenge(RFC 7636 §4.2). */
    public static String codeChallenge(String codeVerifier) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    private static boolean wellFormed(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    private String newToken() {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    private static String key(String state) {
        return PREFIX + RefreshTokenCodec.hash(state);
    }

    private <T> T execute(String operation, RedisScript<T> script, String key, String... args) {
        T result;
        try {
            result = redis.execute(script, List.of(key), (Object[]) args);
        } catch (DataAccessException e) {
            log.error(
                    "oauth state store unavailable. op={} cause={}",
                    operation,
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result == null) {
            log.error("oauth state store returned no result. op={}", operation);
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        return result;
    }

    /** 새 시도의 원문 값. 로그에 남기지 않는다. */
    public record Attempt(String state, String browserToken, String nonce, String codeVerifier) {

        @Override
        public String toString() {
            return "Attempt[]";
        }
    }

    /** 소비한 시도에서 코드 교환에 필요한 값. */
    public record Grant(String nonce, String codeVerifier) {

        @Override
        public String toString() {
            return "Grant[]";
        }
    }
}
