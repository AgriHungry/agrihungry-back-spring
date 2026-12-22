package com.agrihungry.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Redis 장애 시 ‘안전한 503’과 ‘결과 불명 503’, 그리고 제한 저장소 장애의 무우회를 확인한다. 모든 Redis 명령은 스크립트 실행 한 곳을 지난다. */
class RedisFailureTest {

    /** 스크립트 실행을 항상 실패시키는 템플릿. */
    private static final class DownRedis extends StringRedisTemplate {
        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            throw new RedisConnectionFailureException("down");
        }
    }

    private final StringRedisTemplate down = new DownRedis();
    private final AuthSessionStore store = new AuthSessionStore(down);

    @Test
    @DisplayName("조회·생성·폐기 실패는 503 AUTH_STATE_UNAVAILABLE이다")
    void storeFailures_areStateUnavailable() {
        Instant now = Instant.now();
        assertThatThrownBy(() -> store.find("0b0e7d1a-6c5f-4a53-9a9e-2f6a1d3c4b5e"))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
        assertThatThrownBy(() -> store.create("sid", 1L, 0, "hash", now, Duration.ofDays(14)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
        assertThatThrownBy(() -> store.revoke("sid", 1L, "hash", 0))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
    }

    @Test
    @DisplayName("회전 명령을 보낸 뒤의 실패는 결과를 알 수 없으므로 503 AUTH_REFRESH_OUTCOME_UNKNOWN이다")
    void rotateFailure_isOutcomeUnknown() {
        assertThatThrownBy(() -> store.rotate("sid", 1L, "old", "new", 0, Instant.now(), Duration.ofDays(14)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_REFRESH_OUTCOME_UNKNOWN);
                    assertThat(e.getErrorCode().getStatus().value()).isEqualTo(503);
                });
    }

    /** 스크립트가 null을 돌려주는(결과를 확인할 수 없는) 템플릿. */
    private static final class NullRedis extends StringRedisTemplate {
        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            return null;
        }
    }

    @Test
    @DisplayName("생성·폐기 결과가 null이면 성공으로 보지 않고 503 AUTH_STATE_UNAVAILABLE이다")
    void nullResults_areStateUnavailable() {
        AuthSessionStore nullStore = new AuthSessionStore(new NullRedis());

        assertThatThrownBy(() -> nullStore.create("sid", 1L, 0, "hash", Instant.now(), Duration.ofDays(14)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
        assertThatThrownBy(() -> nullStore.revoke("sid", 1L, null, 0))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
    }

    @Test
    @DisplayName("정리용 삭제는 실패해도 예외를 던지지 않는다")
    void revokeQuietly_swallows() {
        store.revokeQuietly("sid", 1L, 0);
    }

    @Test
    @DisplayName("제한 저장소 장애는 우회하지 않고 503 AUTH_STATE_UNAVAILABLE이다")
    void rateLimiterFailure_isNotBypassed() {
        AuthRateLimiter limiter = new AuthRateLimiter(down, new MutableClock());

        assertThatThrownBy(() -> limiter.reserveLogin("a@example.com", "127.0.0.1"))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
        assertThatThrownBy(() -> limiter.checkAvailability("127.0.0.1"))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
    }
}
