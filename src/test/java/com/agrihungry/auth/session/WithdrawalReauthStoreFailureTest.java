package com.agrihungry.auth.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.session.WithdrawalReauthStore.Binding;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.SocialProvider;
import java.util.List;
import java.util.function.Function;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** 탈퇴 재인증 저장소의 장애는 통과시키지 않고 503 {@code AUTH_STATE_UNAVAILABLE}이다. 형식이 틀린 값은 Redis에 닿기 전에 거부한다. */
class WithdrawalReauthStoreFailureTest {

    private static final String TOKEN = "a".repeat(43);
    private static final Binding BINDING = new Binding(1L, "sid", 0);

    private static final class DownRedis extends StringRedisTemplate {
        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            throw new RedisConnectionFailureException("down");
        }
    }

    private static final class NullRedis extends StringRedisTemplate {
        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            return null;
        }
    }

    @Test
    @DisplayName("Redis 오류·결과 없음: 모든 작업이 503 AUTH_STATE_UNAVAILABLE이다")
    void failuresAreStateUnavailable() {
        for (StringRedisTemplate redis : List.of(new DownRedis(), new NullRedis())) {
            WithdrawalReauthStore store = new WithdrawalReauthStore(redis, new MutableClock());
            List<Function<WithdrawalReauthStore, Object>> operations = List.of(
                    s -> s.issueState(SocialProvider.GOOGLE, BINDING),
                    s -> s.consumeState(SocialProvider.GOOGLE, TOKEN, TOKEN),
                    s -> s.issuePending(BINDING, SocialProvider.GOOGLE, "subject", true),
                    s -> s.readPending(TOKEN, BINDING),
                    s -> s.saveCode(TOKEN, BINDING, "id", "mac"),
                    s -> s.issueProof(TOKEN, BINDING, null, null),
                    s -> s.consumeProof(TOKEN, BINDING),
                    s -> {
                        s.revokeCode(TOKEN, "id");
                        return null;
                    });
            for (Function<WithdrawalReauthStore, Object> operation : operations) {
                assertUnavailable(() -> operation.apply(store));
            }
        }
    }

    @Test
    @DisplayName("형식이 틀린 state·쿠키·증명은 저장소를 부르지 않고 없음으로 끝난다")
    void malformedTokensNeverReachRedis() {
        WithdrawalReauthStore store = new WithdrawalReauthStore(new DownRedis(), new MutableClock());
        for (String bad : new String[] {null, "", "short", "a".repeat(44), "a".repeat(42) + "!"}) {
            assertThat(store.consumeState(SocialProvider.GOOGLE, bad, TOKEN)).isEmpty();
            assertThat(store.consumeState(SocialProvider.GOOGLE, TOKEN, bad)).isEmpty();
            assertThat(store.readPending(bad, BINDING).status()).isEqualTo(WithdrawalReauthStore.PendingStatus.MISSING);
            assertThat(store.saveCode(bad, BINDING, "id", "mac").outcome())
                    .isEqualTo(WithdrawalReauthStore.CodeIssue.Outcome.MISSING);
            assertThat(store.issueProof(bad, BINDING, null, null).outcome())
                    .isEqualTo(WithdrawalReauthStore.ProofOutcome.MISSING);
            assertThat(store.consumeProof(bad, BINDING)).isEmpty();
            store.revokeCode(bad, "id");
        }
    }

    /** 증명 소비 스크립트가 미리 정한 목록을 돌려준다. */
    private static final class FixedRedis extends StringRedisTemplate {
        private final List<?> result;

        FixedRedis(List<?> result) {
            this.result = result;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            return (T) result;
        }
    }

    @Test
    @DisplayName("SCRUM-27 증명 token 필드: 이전 2칸 결과·빈 필드는 token 없음, 봉투·수령 시각이 맞을 때만 보관, 하나라도 틀리면 token 없음(값 비노출)")
    void consumeProofReadsOptionalTokenFields() {
        String envelope = "v1:" + "A".repeat(16) + ":" + "B".repeat(40);
        assertThat(consumed(List.of("GOOGLE", "sub")).custody()).isNull();
        assertThat(consumed(List.of("GOOGLE", "sub", "", "")).custody()).isNull();

        WithdrawalReauthStore.ProvenIdentity proven = consumed(List.of("NAVER", "sub", envelope, "1765155600123"));
        assertThat(proven.provider()).isEqualTo(SocialProvider.NAVER);
        assertThat(proven.subject()).isEqualTo("sub");
        assertThat(proven.custody().ciphertext()).isEqualTo(envelope);
        assertThat(proven.custody().tokenReceivedAt()).isEqualTo(java.time.Instant.ofEpochMilli(1765155600123L));
        assertThat(proven.toString()).doesNotContain(envelope, "sub", "1765155600123");

        for (List<String> malformed : List.of(
                List.of("GOOGLE", "sub", envelope, ""),
                List.of("GOOGLE", "sub", "", "1765155600123"),
                List.of("GOOGLE", "sub", envelope, "0"),
                List.of("GOOGLE", "sub", envelope, "-5"),
                List.of("GOOGLE", "sub", envelope, "12x"),
                List.of("GOOGLE", "sub", "raw-provider-token", "1765155600123"),
                List.of("GOOGLE", "sub", "v0:" + "A".repeat(16) + ":" + "B".repeat(40), "1765155600123"))) {
            WithdrawalReauthStore.ProvenIdentity identity = consumed(malformed);
            assertThat(identity.subject()).isEqualTo("sub");
            assertThat(identity.custody()).as(malformed.toString()).isNull();
        }
    }

    private static WithdrawalReauthStore.ProvenIdentity consumed(List<?> scriptResult) {
        return new WithdrawalReauthStore(new FixedRedis(scriptResult), new MutableClock())
                .consumeProof(TOKEN, BINDING)
                .orElseThrow();
    }

    private static void assertUnavailable(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_STATE_UNAVAILABLE));
    }
}
