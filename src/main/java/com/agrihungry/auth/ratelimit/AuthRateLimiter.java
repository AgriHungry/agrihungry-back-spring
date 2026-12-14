package com.agrihungry.auth.ratelimit;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.RateLimitExceededException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 요청 제한(D04). 고정 창(fixed window)이며 키에 창 번호를 넣어 시간으로 한정한다. 창이 끝나면 키가 바뀌므로 창 밖으로 잠금이 이어지지 않는다.
 *
 * <ul>
 *   <li>A-4 로그인: 실패 횟수를 정규화한 이메일 5회/15분, IP 30회/15분으로 센다. 하나라도 넘으면 제한한다(ANY). 이메일이 없는 계정도 같은 규칙이다.
 *   <li>A-1·A-2 가용성 조회: IP 30회/분을 함께 쓴다.
 *   <li>M-5·M-6 현재 비밀번호 확인(두 API가 카운터를 공유. 잠정 값, D04 범위 밖): 로그인과 같은 한도를 회원 5회/15분·IP 30회/15분으로 쓰되 키를 분리해 로그인 카운터에 영향을 주지
 *       않는다.
 *   <li>A-7 소셜 로그인 시작(잠정 값, API v2에 없음): IP 30회/분.
 *   <li>A-10 재설정 코드 발급: 이메일 3회/15분·IP 20회/시간, 이메일당 재발급 간격 60초. 대상 여부와 관계없이 센다.
 *   <li>A-13 소셜 가입 확인 코드 발송(잠정 값, API v2에 없음): 수신 주소 5회/시간·IP 20회/시간. 재발송 간격 60초는 가입 시도별(증명 저장소).
 *   <li>M-15 탈퇴 재인증 시작(잠정 값): 회원 10회/15분. M-18 탈퇴 확인 메일(잠정 값): 회원 5회/시간·IP 20회/시간, 재발송 간격 60초는 확인 기록별.
 *   <li>구독 시작·카드 변경(EXP-subscription 실험): 두 API를 합쳐 회원 10회/10분. 호출마다 결제사를 부르고 시작은 행도 남기므로 묶어 둔다.
 * </ul>
 *
 * <p>로그인은 비밀번호 검증 <b>전에</b> 두 카운터를 한 스크립트로 원자적으로 확인·예약하고, 성공하면 되돌린다. 그래서 동시 요청이 검증 전에 한꺼번에 통과해 한도를
 * 우회할 수 없다. 저장소 오류는 503 {@code AUTH_STATE_UNAVAILABLE}이며 제한 없이 통과시키지 않는다. 키에는 이메일·IP 원문 대신 해시를 쓴다.
 */
@Slf4j
@Component
public class AuthRateLimiter {

    public static final int LOGIN_EMAIL_LIMIT = 5;
    public static final int LOGIN_IP_LIMIT = 30;
    public static final Duration LOGIN_WINDOW = Duration.ofMinutes(15);
    public static final int AVAILABILITY_IP_LIMIT = 30;
    public static final Duration AVAILABILITY_WINDOW = Duration.ofMinutes(1);
    public static final int OAUTH_START_IP_LIMIT = 30;
    public static final Duration OAUTH_START_WINDOW = Duration.ofMinutes(1);

    /** KEYS: email, ip. ARGV: emailLimit, ipLimit, ttl. 0 통과(두 카운터 +1), 1 이메일 초과, 2 IP 초과. 초과 시 증가시키지 않는다. */
    private static final String RESERVE = """
            local e = tonumber(redis.call('GET', KEYS[1]) or '0')
            local i = tonumber(redis.call('GET', KEYS[2]) or '0')
            if e >= tonumber(ARGV[1]) then return 1 end
            if i >= tonumber(ARGV[2]) then return 2 end
            if redis.call('INCR', KEYS[1]) == 1 then redis.call('EXPIRE', KEYS[1], ARGV[3]) end
            if redis.call('INCR', KEYS[2]) == 1 then redis.call('EXPIRE', KEYS[2], ARGV[3]) end
            return 0
            """;

    /** KEYS: email, ip. 로그인 성공 시 예약을 되돌린다. */
    private static final String REFUND = """
            for _, key in ipairs(KEYS) do
              local v = tonumber(redis.call('GET', key) or '0')
              if v > 1 then redis.call('DECR', key) elseif v == 1 then redis.call('DEL', key) end
            end
            return 1
            """;

    /** KEYS: ip. ARGV: ttl. 증가 후 값을 돌려준다. */
    private static final String COUNT = """
            local c = redis.call('INCR', KEYS[1])
            if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return c
            """;

    public static final int RESET_EMAIL_LIMIT = 3;
    public static final Duration RESET_EMAIL_WINDOW = Duration.ofMinutes(15);
    public static final int RESET_IP_LIMIT = 20;
    public static final Duration RESET_IP_WINDOW = Duration.ofHours(1);
    public static final Duration RESET_RESEND_INTERVAL = Duration.ofSeconds(60);

    /** [잠정, 팀 확인 전] A-13 발송 한도. D04 재설정 한도와 별개이며 재설정 값을 바꾸지 않는다. */
    public static final int SIGNUP_EMAIL_RECIPIENT_LIMIT = 5;

    public static final int SIGNUP_EMAIL_IP_LIMIT = 20;
    public static final Duration SIGNUP_EMAIL_WINDOW = Duration.ofHours(1);

    /**
     * KEYS: email, ip, resend. ARGV: emailLimit, ipLimit, emailTtl, ipTtl, now(ms), resendMillis, resendTtl(초). 0 통과(셋 다 기록), -1 이메일 초과, -2
     * IP 초과, 양수는 재발급 간격의 남은 ms. 거부하면 아무것도 바꾸지 않는다.
     */
    private static final String RESERVE_RESET = """
            if tonumber(redis.call('GET', KEYS[1]) or '0') >= tonumber(ARGV[1]) then return -1 end
            if tonumber(redis.call('GET', KEYS[2]) or '0') >= tonumber(ARGV[2]) then return -2 end
            local wait = tonumber(redis.call('GET', KEYS[3]) or '0') - tonumber(ARGV[5])
            if wait > 0 then return wait end
            if redis.call('INCR', KEYS[1]) == 1 then redis.call('EXPIRE', KEYS[1], ARGV[3]) end
            if redis.call('INCR', KEYS[2]) == 1 then redis.call('EXPIRE', KEYS[2], ARGV[4]) end
            redis.call('SET', KEYS[3], tonumber(ARGV[5]) + tonumber(ARGV[6]), 'EX', ARGV[7])
            return 0
            """;

    private static final RedisScript<Long> RESERVE_RESET_SCRIPT = new DefaultRedisScript<>(RESERVE_RESET, Long.class);
    private static final RedisScript<Long> RESERVE_SCRIPT = new DefaultRedisScript<>(RESERVE, Long.class);
    private static final RedisScript<Long> REFUND_SCRIPT = new DefaultRedisScript<>(REFUND, Long.class);
    private static final RedisScript<Long> COUNT_SCRIPT = new DefaultRedisScript<>(COUNT, Long.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    public AuthRateLimiter(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** 로그인 시도를 예약한다. 한도를 넘으면 429(Retry-After), 저장소 오류면 503. */
    public LoginReservation reserveLogin(String normalizedEmail, String clientIp) {
        return reserve("auth:rl:login:email:", normalizedEmail, "auth:rl:login:ip:", clientIp);
    }

    /** M-5·M-6 현재 비밀번호 확인 시도를 예약한다. 되돌리기는 {@link #refundLogin}과 같다. 한도를 넘으면 429, 저장소 오류면 503. */
    public LoginReservation reservePasswordCheck(long memberId, String clientIp) {
        return reserve("auth:rl:password:member:", Long.toString(memberId), "auth:rl:password:ip:", clientIp);
    }

    private LoginReservation reserve(String subjectPrefix, String subject, String ipPrefix, String clientIp) {
        long window = LOGIN_WINDOW.toSeconds();
        long bucket = bucket(window);
        String subjectKey = subjectPrefix + bucket + ":" + digest(subject);
        String ipKey = ipPrefix + bucket + ":" + digest(clientIp);
        Long result;
        try {
            result = redis.execute(
                    RESERVE_SCRIPT,
                    List.of(subjectKey, ipKey),
                    Integer.toString(LOGIN_EMAIL_LIMIT),
                    Integer.toString(LOGIN_IP_LIMIT),
                    Long.toString(secondsLeft(window, bucket) + 1));
        } catch (DataAccessException e) {
            throw unavailable("reserve", e);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result != 0L) {
            throw new RateLimitExceededException(secondsLeft(window, bucket));
        }
        return new LoginReservation(subjectKey, ipKey);
    }

    /** 로그인 성공(또는 자격 증명 실패가 아닌 사유로 끝남) 시 예약을 되돌린다. 실패해도 더 엄격한 쪽이므로 흐름을 막지 않는다. */
    public void refundLogin(LoginReservation reservation) {
        try {
            redis.execute(REFUND_SCRIPT, List.of(reservation.emailKey(), reservation.ipKey()));
        } catch (DataAccessException e) {
            log.warn("login rate limit refund failed. cause={}", e.getClass().getSimpleName());
        }
    }

    /** A-1·A-2 공통 IP 제한. 한도를 넘으면 429(Retry-After), 저장소 오류면 503. */
    public void checkAvailability(String clientIp) {
        countByIp("availability", AVAILABILITY_WINDOW, AVAILABILITY_IP_LIMIT, clientIp);
    }

    /** A-7 IP 제한(잠정). 한도를 넘으면 429(Retry-After), 저장소 오류면 503. */
    public void checkOAuthStart(String clientIp) {
        countByIp("oauth-start", OAUTH_START_WINDOW, OAUTH_START_IP_LIMIT, clientIp);
    }

    private void countByIp(String scope, Duration duration, int limit, String clientIp) {
        long window = duration.toSeconds();
        long bucket = bucket(window);
        Long count;
        try {
            count = redis.execute(
                    COUNT_SCRIPT,
                    List.of("auth:rl:" + scope + ":ip:" + bucket + ":" + digest(clientIp)),
                    Long.toString(secondsLeft(window, bucket) + 1));
        } catch (DataAccessException e) {
            throw unavailable(scope, e);
        }
        if (count == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (count > limit) {
            throw new RateLimitExceededException(secondsLeft(window, bucket));
        }
    }

    /** A-10 발급을 예약한다(되돌리지 않는다). 한도·간격에 걸리면 429(Retry-After), 저장소 오류면 503. */
    public void reservePasswordResetCode(String normalizedEmail, String clientIp) {
        long emailWindow = RESET_EMAIL_WINDOW.toSeconds();
        long ipWindow = RESET_IP_WINDOW.toSeconds();
        long emailBucket = bucket(emailWindow);
        long ipBucket = bucket(ipWindow);
        String email = digest(normalizedEmail);
        Long result;
        try {
            result = redis.execute(
                    RESERVE_RESET_SCRIPT,
                    List.of(
                            "auth:rl:reset:email:" + emailBucket + ":" + email,
                            "auth:rl:reset:ip:" + ipBucket + ":" + digest(clientIp),
                            "auth:rl:reset:resend:" + email),
                    Integer.toString(RESET_EMAIL_LIMIT),
                    Integer.toString(RESET_IP_LIMIT),
                    Long.toString(secondsLeft(emailWindow, emailBucket) + 1),
                    Long.toString(secondsLeft(ipWindow, ipBucket) + 1),
                    Long.toString(clock.millis()),
                    Long.toString(RESET_RESEND_INTERVAL.toMillis()),
                    Long.toString(RESET_RESEND_INTERVAL.toSeconds() + 1));
        } catch (DataAccessException e) {
            throw unavailable("password-reset", e);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result == -1L) {
            throw new RateLimitExceededException(secondsLeft(emailWindow, emailBucket));
        }
        if (result == -2L) {
            throw new RateLimitExceededException(secondsLeft(ipWindow, ipBucket));
        }
        if (result > 0L) {
            throw new RateLimitExceededException(Math.ceilDiv(result.longValue(), 1000L));
        }
    }

    /**
     * A-13 발송을 예약한다(되돌리지 않는다). 수신 주소·IP 카운터를 로그인과 같은 스크립트로 원자적으로 확인·증가하며 키는 분리한다. 재발송 간격은 가입 시도별로
     * {@code SocialSignupProofStore}가 코드 저장과 함께 원자적으로 본다. 한도에 걸리면 429(Retry-After), 저장소 오류면 503.
     */
    public void reserveSignupEmailCode(String normalizedEmail, String clientIp) {
        long window = SIGNUP_EMAIL_WINDOW.toSeconds();
        long bucket = bucket(window);
        Long result;
        try {
            result = redis.execute(
                    RESERVE_SCRIPT,
                    List.of(
                            "auth:rl:signup-email:email:" + bucket + ":" + digest(normalizedEmail),
                            "auth:rl:signup-email:ip:" + bucket + ":" + digest(clientIp)),
                    Integer.toString(SIGNUP_EMAIL_RECIPIENT_LIMIT),
                    Integer.toString(SIGNUP_EMAIL_IP_LIMIT),
                    Long.toString(secondsLeft(window, bucket) + 1));
        } catch (DataAccessException e) {
            throw unavailable("signup-email", e);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result != 0L) {
            throw new RateLimitExceededException(secondsLeft(window, bucket));
        }
    }

    /** [잠정, 팀 확인 전] M-15 재인증 시작: 회원 10회/15분. 제공자로 보내는 시도마다 Redis 기록이 생기므로 묶어 둔다. */
    public static final int WITHDRAWAL_REAUTH_START_LIMIT = 10;

    public static final Duration WITHDRAWAL_REAUTH_START_WINDOW = Duration.ofMinutes(15);

    /** [잠정, 팀 확인 전] M-18 메일 발급: 회원 5회/시간·IP 20회/시간(A-13과 같은 값, 키는 분리). 재발송 간격 60초는 확인 기록별. */
    public static final int WITHDRAWAL_EMAIL_MEMBER_LIMIT = 5;

    public static final int WITHDRAWAL_EMAIL_IP_LIMIT = 20;
    public static final Duration WITHDRAWAL_EMAIL_WINDOW = Duration.ofHours(1);

    /** M-15 회원별 제한(잠정). 한도를 넘으면 429(Retry-After), 저장소 오류면 503. */
    public void checkWithdrawalReauthStart(long memberId) {
        countByMember("withdrawal-reauth", WITHDRAWAL_REAUTH_START_WINDOW, WITHDRAWAL_REAUTH_START_LIMIT, memberId);
    }

    /** 구독 시작·카드 변경이 함께 쓰는 회원별 한도(EXP-subscription 실험). */
    public static final int SUBSCRIPTION_CARD_LIMIT = 10;

    public static final Duration SUBSCRIPTION_CARD_WINDOW = Duration.ofMinutes(10);

    /** 구독 시작·카드 변경의 회원별 제한. 한도를 넘으면 429(Retry-After), 저장소 오류면 503. */
    public void checkSubscriptionCard(long memberId) {
        countByMember("subscription-card", SUBSCRIPTION_CARD_WINDOW, SUBSCRIPTION_CARD_LIMIT, memberId);
    }

    private void countByMember(String scope, Duration duration, int limit, long memberId) {
        long window = duration.toSeconds();
        long bucket = bucket(window);
        Long count;
        try {
            count = redis.execute(
                    COUNT_SCRIPT,
                    List.of("auth:rl:" + scope + ":member:" + bucket + ":" + digest(Long.toString(memberId))),
                    Long.toString(secondsLeft(window, bucket) + 1));
        } catch (DataAccessException e) {
            throw unavailable(scope, e);
        }
        if (count == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (count > limit) {
            throw new RateLimitExceededException(secondsLeft(window, bucket));
        }
    }

    /** M-18 발급을 예약한다(되돌리지 않는다). 회원·IP 카운터를 원자적으로 확인·증가한다. 한도에 걸리면 429, 저장소 오류면 503. */
    public void reserveWithdrawalEmailCode(long memberId, String clientIp) {
        long window = WITHDRAWAL_EMAIL_WINDOW.toSeconds();
        long bucket = bucket(window);
        Long result;
        try {
            result = redis.execute(
                    RESERVE_SCRIPT,
                    List.of(
                            "auth:rl:withdrawal-email:member:" + bucket + ":" + digest(Long.toString(memberId)),
                            "auth:rl:withdrawal-email:ip:" + bucket + ":" + digest(clientIp)),
                    Integer.toString(WITHDRAWAL_EMAIL_MEMBER_LIMIT),
                    Integer.toString(WITHDRAWAL_EMAIL_IP_LIMIT),
                    Long.toString(secondsLeft(window, bucket) + 1));
        } catch (DataAccessException e) {
            throw unavailable("withdrawal-email", e);
        }
        if (result == null) {
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
        if (result != 0L) {
            throw new RateLimitExceededException(secondsLeft(window, bucket));
        }
    }

    private long bucket(long windowSeconds) {
        return clock.instant().getEpochSecond() / windowSeconds;
    }

    private long secondsLeft(long windowSeconds, long bucket) {
        return Math.max(1, (bucket + 1) * windowSeconds - clock.instant().getEpochSecond());
    }

    private static BusinessException unavailable(String operation, DataAccessException e) {
        log.error(
                "rate limit store unavailable. op={} cause={}",
                operation,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
    }

    /** 이메일·IP 원문을 Redis 키에 남기지 않기 위한 해시(앞 32자리 hex). */
    private static String digest(String value) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    public record LoginReservation(String emailKey, String ipKey) {}
}
