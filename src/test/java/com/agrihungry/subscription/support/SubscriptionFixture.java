package com.agrihungry.subscription.support;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.service.SubscriptionBenefits;
import com.agrihungry.subscription.service.SubscriptionCycle;
import com.agrihungry.subscription.service.SubscriptionLedger;
import com.agrihungry.subscription.service.SubscriptionNotices;
import com.agrihungry.subscription.service.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 서비스 객체를 메모리 매퍼·가짜 결제사·가변 시계로 조립한다. */
public class SubscriptionFixture {

    public static final long MEMBER = 7L;
    public static final String TERMS = "plus-2026-12-11";
    public static final Instant START = Instant.parse("2026-12-11T01:00:00Z");

    public final MutableClock clock = new MutableClock();
    public final InMemorySubscriptionMapper mapper = new InMemorySubscriptionMapper();
    public final ProfileMapper members = mock(ProfileMapper.class);
    public final ScriptedGateway gateway = new ScriptedGateway(new FakePaymentGateway(clock));
    public final AiProperties ai = aiProperties();
    public final SubscriptionProperties properties;
    public final TransactionTemplate tx = new TransactionTemplate(mock(PlatformTransactionManager.class));
    public final BillingKeyCipher cipher;
    public final SubscriptionBenefits benefits;
    /** 요청 제한의 카운터. 키에 창 번호가 있어 만료 없이도 창이 지나면 새로 센다. */
    public final StringRedisTemplate redis = countingRedis();

    public final SubscriptionLedger ledger;
    public final SubscriptionService service;
    public final SubscriptionCycle cycle;
    public final NoticeMailer mail = new NoticeMailer();
    public final SubscriptionNotices notices;

    public SubscriptionFixture() {
        this(true);
    }

    public SubscriptionFixture(boolean enabled) {
        this(enabled, "https://agrimate.example/subscription/manage");
    }

    /** @param manageUrl 결제 실패 안내 메일에 넣을 구독 관리 주소(비우면 링크 없음) */
    public SubscriptionFixture(String manageUrl) {
        this(true, manageUrl);
    }

    private SubscriptionFixture(boolean enabled, String manageUrl) {
        clock.setTo(START);
        when(members.lockForUpdate(anyLong())).thenReturn(Optional.of(new MemberLock("ACTIVE", "n")));
        properties = new SubscriptionProperties(
                enabled,
                "fake",
                new SubscriptionProperties.Plan(
                        "plus-monthly",
                        "agrimate 플러스",
                        990,
                        TERMS,
                        Duration.ofDays(7),
                        Map.of("price-chat", 100, "crop-coaching", 30)),
                new SubscriptionProperties.Toss("https://api.tosspayments.com", "", null, null, null),
                new SubscriptionProperties.Encryption(Map.of(), null),
                new SubscriptionProperties.Scheduler(
                        true,
                        Duration.ofMinutes(1),
                        20,
                        Duration.ofMinutes(3),
                        Duration.ofMinutes(5),
                        Duration.ofDays(1),
                        5,
                        Duration.ofMinutes(2),
                        5,
                        5),
                new SubscriptionProperties.Renewal(
                        List.of(Duration.ofDays(1), Duration.ofDays(3)),
                        Duration.ofDays(3),
                        Duration.ofHours(1),
                        Duration.ofDays(1),
                        Duration.ofDays(1),
                        Duration.ofHours(1)),
                new SubscriptionProperties.Notice(manageUrl, Duration.ofMinutes(10), 3, Duration.ofDays(1)));
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        cipher = new BillingKeyCipher(Map.of(1, key), 1, new byte[32]);
        benefits = new SubscriptionBenefits(properties, ai, mapper, tx, clock);
        ledger = new SubscriptionLedger(properties, mapper, members, tx, clock);
        service = new SubscriptionService(
                properties, ai, mapper, members, cipher, gateway, ledger, new AuthRateLimiter(redis, clock), tx, clock);
        notices = new SubscriptionNotices(properties, mapper, mail, tx, clock);
        cycle = new SubscriptionCycle(properties, mapper, members, cipher, gateway, ledger, notices, tx, clock);
    }

    /** 설정 가격을 바꿔 다시 띄운 주기 처리(안내 메일 포함). 저장된 행과 결제사는 그대로다. */
    public SubscriptionCycle cycleWithAmount(int amount) {
        SubscriptionProperties changed = withAmount(amount);
        SubscriptionNotices changedNotices = new SubscriptionNotices(changed, mapper, mail, tx, clock);
        return new SubscriptionCycle(changed, mapper, members, cipher, gateway, ledger, changedNotices, tx, clock);
    }

    /** 설정 가격을 바꿔 다시 띄운 요청 처리. 저장된 행과 결제사는 그대로다. */
    public SubscriptionService serviceWithAmount(int amount) {
        return new SubscriptionService(
                withAmount(amount),
                ai,
                mapper,
                members,
                cipher,
                gateway,
                ledger,
                new AuthRateLimiter(redis, clock),
                tx,
                clock);
    }

    private SubscriptionProperties withAmount(int amount) {
        SubscriptionProperties.Plan plan = properties.plan();
        return new SubscriptionProperties(
                properties.enabled(),
                properties.gateway(),
                new SubscriptionProperties.Plan(
                        plan.code(), plan.name(), amount, plan.termsVersion(), plan.refundWindow(), plan.dailyLimits()),
                properties.toss(),
                properties.encryption(),
                properties.scheduler(),
                properties.renewal(),
                properties.notice());
    }

    /** 성공하는 카드로 구독을 시작한다. */
    public void subscribe() {
        service.start(MEMBER, "fake-ok", TERMS);
    }

    private static StringRedisTemplate countingRedis() {
        Map<Object, Long> counts = new HashMap<>();
        return mock(StringRedisTemplate.class, call -> {
            if (!call.getMethod().getName().equals("execute")) {
                return null;
            }
            List<?> keys = (List<?>) call.getRawArguments()[1];
            return counts.merge(keys.getFirst(), 1L, Long::sum);
        });
    }

    private static AiProperties aiProperties() {
        return new AiProperties(
                true,
                new AiProperties.Provider(null, "k", Duration.ofSeconds(1), Duration.ofSeconds(1), 0),
                3,
                Duration.ofSeconds(45),
                Map.of(
                        "price-chat", new AiProperties.Profile(true, "m", 800, 30, null, null),
                        "crop-coaching", new AiProperties.Profile(true, "m", 800, 10, null, null)),
                new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1)));
    }
}
