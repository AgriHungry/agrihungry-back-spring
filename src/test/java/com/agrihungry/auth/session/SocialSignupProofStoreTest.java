package com.agrihungry.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** 가입 증명 저장소의 장애·결과 없음은 통과시키지 않고 503이다. */
class SocialSignupProofStoreTest {

    private static final String TOKEN = "A".repeat(43);

    @Test
    @DisplayName("Redis 오류: 발급·확인·소비·코드 발급·확인·무효화 모두 503 AUTH_STATE_UNAVAILABLE이다")
    void redisFailureIsStateUnavailable() {
        assertAllUnavailable(new StringRedisTemplate() {
            @Override
            public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
                throw new RedisConnectionFailureException("down");
            }
        });
    }

    @Test
    @DisplayName("결과 없음: 발급·확인·소비 모두 503 AUTH_STATE_UNAVAILABLE이다")
    void missingResultIsStateUnavailable() {
        assertAllUnavailable(new StringRedisTemplate() {
            @Override
            public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
                return null;
            }
        });
    }

    private static void assertAllUnavailable(StringRedisTemplate redis) {
        SocialSignupProofStore store = new SocialSignupProofStore(redis, new MutableClock());
        assertUnavailable(() -> store.issue(SocialProvider.GOOGLE, "sub", "a@example.com"));
        assertUnavailable(() -> store.find(TOKEN));
        assertUnavailable(() -> store.consume(TOKEN));
        assertUnavailable(() -> store.issuePendingEmail(SocialProvider.NAVER, "sub"));
        assertUnavailable(() -> store.saveCode(TOKEN, "issue-1", "mac", "a@example.com"));
        assertUnavailable(() -> store.verifyCode(TOKEN, "issue-1", "mac"));
        assertUnavailable(() -> store.revokeCode(TOKEN, "issue-1"));
    }

    private static void assertUnavailable(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
    }
}
