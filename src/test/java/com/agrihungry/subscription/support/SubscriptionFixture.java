package com.agrihungry.subscription.support;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.crypto.BillingKeyCipher;
import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.service.BillingKeyDeletion;
import com.agrihungry.subscription.service.SubscriptionBenefits;
import com.agrihungry.subscription.service.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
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
    public final FakePaymentGateway gateway = new FakePaymentGateway(clock);
    public final AiProperties ai = aiProperties();
    public final SubscriptionProperties properties;
    public final TransactionTemplate tx = new TransactionTemplate(mock(PlatformTransactionManager.class));
    public final BillingKeyCipher cipher;
    public final SubscriptionBenefits benefits;
    public final BillingKeyDeletion deletion;
    public final SubscriptionService service;

    public SubscriptionFixture() {
        this(true);
    }

    public SubscriptionFixture(boolean enabled) {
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
                new SubscriptionProperties.Toss("https://api.tosspayments.com", "", null, null),
                new SubscriptionProperties.Encryption(Map.of(), null));
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        cipher = new BillingKeyCipher(Map.of(1, key), 1, new byte[32]);
        benefits = new SubscriptionBenefits(properties, ai, mapper, tx, clock);
        deletion = new BillingKeyDeletion(mapper, cipher, gateway, tx, clock);
        service = new SubscriptionService(properties, ai, mapper, members, cipher, gateway, deletion, tx, clock);
    }

    /** 성공하는 카드로 구독을 시작한다. */
    public void subscribe() {
        service.start(MEMBER, "fake-ok", TERMS);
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
