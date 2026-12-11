package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.AiClient;
import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiTransientException;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.conversation.AiConversationRequest;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.quota.AiDailyLimits;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.ai.tool.AiToolRegistry;
import com.agrihungry.ai.usage.AiUsageRecorder;
import com.agrihungry.chat.service.AiUsageQueryService;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.subscription.service.SubscriptionBenefits;
import com.agrihungry.subscription.support.SubscriptionFixture;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 등급별 AI 하루 한도와 유료분 사용 기록. 실제 {@link AiQuota}·{@link SubscriptionBenefits}를 메모리 카운터로 돌린다(Lua 자체는 AI 통합 테스트가 본다). */
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionAiQuotaTest {

    private static final long MEMBER = SubscriptionFixture.MEMBER;
    private static final String CHAT = "price-chat";
    private static final String PHOTO = "crop-coaching";

    private final SubscriptionFixture fx = new SubscriptionFixture();
    private final Map<String, Integer> counters = new HashMap<>();
    private StringRedisTemplate redis;
    private AiQuota quota;
    private final AiClient client = mock(AiClient.class);

    @BeforeEach
    void setUp() {
        redis = redis();
        quota = new AiQuota(redis, fx.ai, fx.benefits, fx.clock);
        when(client.chat(any())).thenReturn(new AiResponse("답", List.of(), AiFinishReason.STOP, AiUsage.NONE, "m"));
    }

    /** {@code execute(script, keys, limit, ttl)}는 소비, {@code execute(script, keys)}는 반환. */
    @SuppressWarnings("unchecked")
    private StringRedisTemplate redis() {
        ValueOperations<String, String> values = mock(ValueOperations.class, call -> {
            Integer used = counters.get((String) call.getArgument(0));
            return used == null ? null : used.toString();
        });
        return mock(StringRedisTemplate.class, call -> {
            if (call.getMethod().getName().equals("opsForValue")) {
                return values;
            }
            Object[] args = call.getRawArguments();
            String key = ((List<String>) args[1]).getFirst();
            Object[] scriptArgs = (Object[]) args[2];
            int used = counters.getOrDefault(key, 0);
            if (scriptArgs.length == 0) {
                counters.put(key, Math.max(0, used - 1));
                return (long) counters.get(key);
            }
            if (used >= Integer.parseInt((String) scriptArgs[0])) {
                return -1L;
            }
            counters.put(key, used + 1);
            return (long) used + 1;
        });
    }

    private AiConversationRunner runner() {
        return new AiConversationRunner(
                client,
                fx.ai,
                mock(AiToolRegistry.class),
                mock(AiPromptLoader.class),
                quota,
                mock(AiUsageRecorder.class),
                fx.clock);
    }

    private static AiConversationRequest ask(String profile) {
        return new AiConversationRequest(profile, MEMBER, List.of(new AiMessage.User("q")));
    }

    private void use(String profile, int times) {
        for (int i = 0; i < times; i++) {
            runner().run(ask(profile));
        }
    }

    private void assertExceeded(String profile) {
        assertThatThrownBy(() -> runner().run(ask(profile)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AI_QUOTA_EXCEEDED));
    }

    private OffsetDateTime paidUsedAt() {
        var at = fx.mapper.onlyPayment().paidUsedAt;
        return at == null ? null : at.atZone(fx.clock.getZone()).toOffsetDateTime();
    }

    @Test
    @DisplayName("무료는 30·10, 플러스는 100·30이고 사용량 응답의 dailyLimit·remaining이 등급을 따른다")
    void limitsByTier() {
        AiUsageQueryService usage = new AiUsageQueryService(fx.ai, quota, fx.benefits);
        assertThat(usage.of(MEMBER).profiles().get(CHAT).dailyLimit()).isEqualTo(30);
        assertThat(quota.remaining(PHOTO, MEMBER)).isEqualTo(10);

        fx.subscribe();

        assertThat(usage.of(MEMBER).profiles().get(CHAT).dailyLimit()).isEqualTo(100);
        assertThat(usage.of(MEMBER).profiles().get(CHAT).remaining()).isEqualTo(100);
        assertThat(usage.of(MEMBER).profiles().get(PHOTO).dailyLimit()).isEqualTo(30);
        assertThat(quota.remaining(PHOTO, MEMBER)).isEqualTo(30);
    }

    @Test
    @DisplayName("하루 중간에 구독하면 쓴 횟수는 그대로이고, 구독이 끝나면 무료 한도를 넘게 쓴 날의 remaining은 0이다")
    void midDaySubscriptionAndExpiry() {
        use(CHAT, 30);
        assertExceeded(CHAT);

        fx.subscribe();
        assertThat(quota.remaining(CHAT, MEMBER)).isEqualTo(70);
        use(CHAT, 5);

        // 혜택 종료 시각이 지났다(스케줄러 없이).
        fx.mapper.onlySubscription().benefitUntil = fx.mapper.onlySubscription().start;

        assertThat(quota.remaining(CHAT, MEMBER)).isZero();
        assertExceeded(CHAT);
    }

    @Test
    @DisplayName("질문 30번째는 기록하지 않고 31번째 성공부터 처음 한 번 기록한다")
    void paidUsageStartsAtThirtyFirstQuestion() {
        fx.subscribe();
        use(CHAT, 30);
        assertThat(fx.mapper.onlyPayment().paidUsedAt).isNull();
        assertThat(fx.mapper.onlyPayment().paidHoldUntil).isNull();

        use(CHAT, 1);
        OffsetDateTime first = paidUsedAt();
        assertThat(first).isNotNull();

        fx.clock.advance(Duration.ofMinutes(10));
        use(CHAT, 1);
        assertThat(paidUsedAt()).isEqualTo(first);
    }

    @Test
    @DisplayName("31번째가 일시 장애로 반환되면 기록하지 않는다(진행 중 표시는 만료까지 남는다)")
    void refundedCallIsNotRecorded() {
        fx.subscribe();
        use(CHAT, 30);
        when(client.chat(any())).thenThrow(AiTransientException.timeout());

        assertThatThrownBy(() -> runner().run(ask(CHAT))).isInstanceOf(AiTransientException.class);

        assertThat(fx.mapper.onlyPayment().paidUsedAt).isNull();
        assertThat(fx.mapper.onlyPayment().paidHoldUntil).isNotNull();
        assertThat(quota.remaining(CHAT, MEMBER)).isEqualTo(70);
    }

    @Test
    @DisplayName("사진은 11번째에 기록하고, 횟수를 쓰지 않는 확인 단계는 기록하지 않는다")
    void photoAndConfirmStep() {
        fx.subscribe();
        use(PHOTO, 10);
        runner().run(ask(PHOTO).withoutQuota());
        assertThat(fx.mapper.onlyPayment().paidUsedAt).isNull();

        use(PHOTO, 1);

        assertThat(fx.mapper.onlyPayment().paidUsedAt).isNotNull();
    }

    @Test
    @DisplayName("환불이 먼저 REFUNDING으로 바꿨으면 무료 한도를 넘는 호출은 횟수를 돌려놓고 AI_QUOTA_EXCEEDED")
    void paidCallLosesToRefund() {
        fx.subscribe();
        use(CHAT, 30);
        // 한도 조회와 유료분 시작 사이에 환불이 커밋한 상황.
        AiDailyLimits racing = new AiDailyLimits() {
            @Override
            public int dailyLimit(String profile, long memberId) {
                int limit = fx.benefits.dailyLimit(profile, memberId);
                fx.mapper.onlySubscription().status = "REFUNDING";
                return limit;
            }

            @Override
            public Optional<PaidUsage> beginPaidUsage(long memberId) {
                return fx.benefits.beginPaidUsage(memberId);
            }
        };
        quota = new AiQuota(redis, fx.ai, racing, fx.clock);

        assertExceeded(CHAT);

        assertThat(counters.values()).containsExactly(30);
        assertThat(fx.mapper.onlyPayment().paidHoldUntil).isNull();
        verify(client, times(30)).chat(any());
    }

    @Test
    @DisplayName("유료분 시작의 DB 오류는 삼키지 않고 횟수를 돌려놓는다")
    void beginFailurePropagates() {
        fx.subscribe();
        use(CHAT, 30);
        SubscriptionBenefits broken = spy(fx.benefits);
        doThrow(new DataAccessResourceFailureException("db")).when(broken).beginPaidUsage(MEMBER);
        quota = new AiQuota(redis, fx.ai, broken, fx.clock);

        assertThatThrownBy(() -> runner().run(ask(CHAT))).isInstanceOf(DataAccessResourceFailureException.class);

        assertThat(counters.values()).containsExactly(30);
    }

    @Test
    @DisplayName("사용 기록 저장이 실패해도 답은 성공하고 ERROR 로그를 남긴다")
    void confirmFailureKeepsAnswer(CapturedOutput output) {
        counters.clear();
        AiDailyLimits failing = new AiDailyLimits() {
            @Override
            public int dailyLimit(String profile, long memberId) {
                return 100;
            }

            @Override
            public Optional<PaidUsage> beginPaidUsage(long memberId) {
                return Optional.of(() -> {
                    throw new DataAccessResourceFailureException("db");
                });
            }
        };
        quota = new AiQuota(redis, fx.ai, failing, fx.clock);
        use(CHAT, 30);

        assertThat(runner().run(ask(CHAT)).text()).isEqualTo("답");

        assertThat(output).contains("ERROR").contains("ai paid usage record failed");
    }

    @Test
    @DisplayName("스위치가 꺼져 있으면 DB를 보지 않고 설정값 그대로다")
    void disabledKeepsConfiguredLimits() {
        var mapper = mock(com.agrihungry.subscription.mapper.SubscriptionMapper.class);
        SubscriptionFixture off = new SubscriptionFixture(false);
        SubscriptionBenefits benefits = new SubscriptionBenefits(off.properties, off.ai, mapper, off.tx, off.clock);

        assertThat(benefits.dailyLimit(CHAT, MEMBER)).isEqualTo(30);
        assertThat(benefits.dailyLimit(PHOTO, MEMBER)).isEqualTo(10);
        assertThat(benefits.tierOf(MEMBER).name()).isEqualTo("FREE");
        assertThat(benefits.beginPaidUsage(MEMBER)).isEmpty();
        verifyNoInteractions(mapper);
        verifyNoInteractions(redis);
    }
}
