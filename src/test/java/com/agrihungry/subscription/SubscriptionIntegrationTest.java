package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.ai.quota.AiDailyLimits;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.agrihungry.subscription.domain.NoticeKind;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import com.agrihungry.subscription.mapper.SubscriptionMapper.NoticeRow;
import com.agrihungry.subscription.mapper.SubscriptionMapper.NoticeTarget;
import com.agrihungry.subscription.service.SubscriptionCycle;
import com.agrihungry.subscription.service.SubscriptionService;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 구독을 켠 상태를 실제 MySQL·Redis와 가짜 결제사로 본다: 마이그레이션, API, 동시성, 탈퇴, 주기 처리의 SQL과 임대. 주기 처리는 스케줄러를 끄고 직접 부른다. */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.subscription.enabled=true",
            "app.subscription.scheduler.enabled=false",
            "app.subscription.encryption.keys.1=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
            "app.subscription.encryption.active-key-version=1"
        })
class SubscriptionIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";
    private static final String TERMS = "plus-2026-12-11";
    private static final String BASE = "/api/v1/subscription";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    @Autowired
    private SubscriptionService subscriptions;

    @Autowired
    private SubscriptionCycle cycle;

    @Autowired
    private SubscriptionMapper mapper;

    @Autowired
    private AiDailyLimits limits;

    @Autowired
    private AiQuota quota;

    @Autowired
    private MemberWithdrawalService withdrawals;

    private long member;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        clock.setTo(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, created_at, updated_at)"
                        + " VALUES ('sub-one@example.com', ?, 'subone', 'USER', 'ACTIVE', NOW(6), NOW(6))",
                passwordEncoder.encode(PASSWORD));
        member = jdbc.queryForObject("SELECT id FROM member WHERE email = 'sub-one@example.com'", Long.class);
        String login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"sub-one@example.com\",\"password\":\"" + PASSWORD + "\"}"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        token = JsonPath.read(login, "$.accessToken");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM subscription_notice");
        jdbc.update("DELETE FROM subscription_payment");
        jdbc.update("DELETE FROM subscription");
        jdbc.update("DELETE FROM billing_method");
        jdbc.update("DELETE FROM subscription_consent");
        jdbc.update("DELETE FROM auth_session_cleanup");
        jdbc.update("DELETE FROM member WHERE email LIKE 'sub-%'");
    }

    private ResultActions fetch(String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions send(String path) throws Exception {
        return mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions start(String authKey) throws Exception {
        return mockMvc.perform(post(BASE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"authKey\":\"" + authKey + "\",\"termsVersion\":\"" + TERMS + "\"}"));
    }

    private String value(String sql) {
        return jdbc.queryForObject(sql, String.class);
    }

    private Map<String, Object> payment() {
        return jdbc.queryForMap("SELECT * FROM subscription_payment");
    }

    @Test
    @DisplayName("요금제는 공개, 나머지는 로그인이 필요하다")
    void planIsPublic() throws Exception {
        mockMvc.perform(get(BASE + "/plan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(990))
                .andExpect(jsonPath("$.freeDailyLimits['price-chat']").value(30))
                .andExpect(jsonPath("$.plusDailyLimits['crop-coaching']").value(30))
                .andExpect(jsonPath("$.refundWindow").value("P7D"))
                .andExpect(jsonPath("$.testPayment").value(true));
        mockMvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BASE + "/refund")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("시작 성공 뒤 내 구독·내 정보·AI 사용량이 PLUS를 반영하고, 다시 시작하면 409")
    void startAndRead() throws Exception {
        fetch(BASE)
                .andExpect(jsonPath("$.status").value("NONE"))
                .andExpect(jsonPath("$.tier").value("FREE"));
        send(BASE + "/billing-auth")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerKey").isNotEmpty());

        start("fake-ok")
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.card.last4").value("789*"))
                .andExpect(jsonPath("$.refund.available").value(true));

        fetch("/api/v1/members/me").andExpect(jsonPath("$.tier").value("PLUS"));
        fetch("/api/v1/ai/usage")
                .andExpect(jsonPath("$.profiles['price-chat'].dailyLimit").value(100))
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(100))
                .andExpect(jsonPath("$.profiles['crop-coaching'].dailyLimit").value(30));
        start("fake-ok")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_ALREADY_EXISTS"));
        assertThat(value("SELECT billing_key_cipher FROM billing_method")).startsWith("v1:");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_consent", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("거절은 FAILED로 남고 다시 구독할 수 있다")
    void declinedThenRetry() throws Exception {
        start("fake-pay-decline")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_PAYMENT_DECLINED"));
        assertThat(value("SELECT status FROM subscription")).isEqualTo("FAILED");
        assertThat(payment().get("status")).isEqualTo("FAILED");
        cycle.runOnce();
        assertThat(value("SELECT billing_key_cipher FROM billing_method")).isNull();

        start("fake-ok").andExpect(status().isCreated());
    }

    @Test
    @DisplayName("결과 불명은 202 PENDING·FREE")
    void unknown() throws Exception {
        start("fake-pay-unknown")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.tier").value("FREE"));
        assertThat(payment().get("status")).isEqualTo("UNKNOWN");
        start("fake-ok").andExpect(status().isConflict());
    }

    @Test
    @DisplayName("같은 회원의 동시 시작은 한 번만 청구한다")
    void concurrentStartChargesOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                calls.add(pool.submit(() -> {
                    go.await();
                    try {
                        subscriptions.start(member, "fake-ok", TERMS);
                        return true;
                    } catch (BusinessException e) {
                        return false;
                    }
                }));
            }
            go.countDown();
            int succeeded = 0;
            for (Future<Boolean> call : calls) {
                succeeded += call.get(30, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(succeeded).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_payment", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("같은 회원의 11번째 시작 요청은 429이고 구독·동의 행을 남기지 않는다")
    void eleventhStartIsRateLimited() throws Exception {
        // 약관 버전이 틀린 요청은 행 없이 거절되지만 횟수에는 든다.
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> subscriptions.start(member, "fake-ok", "old-terms"))
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.SUBSCRIPTION_TERMS_VERSION_MISMATCH);
        }

        // 제한이 없으면 201이고 행이 생길 정상 요청이다.
        start("fake-ok")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        assertThat(count("SELECT COUNT(*) FROM subscription")).isZero();
        assertThat(count("SELECT COUNT(*) FROM subscription_consent")).isZero();
    }

    @Test
    @DisplayName("살아 있는 구독은 DB 제약으로 회원당 하나다")
    void liveSubscriptionIsUnique() throws Exception {
        start("fake-ok").andExpect(status().isCreated());

        assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO subscription (member_id, plan_code, status, created_at, updated_at)"
                                + " VALUES (?, 'plus-monthly', 'PENDING', NOW(6), NOW(6))",
                        member))
                .hasMessageContaining("uk_subscription_live_member");
    }

    @Test
    @DisplayName("해지 예약과 해지 취소")
    void cancelAndResume() throws Exception {
        start("fake-ok");

        send(BASE + "/cancel")
                .andExpect(jsonPath("$.cancelScheduled").value(true))
                .andExpect(jsonPath("$.nextBillingAt").isEmpty())
                .andExpect(jsonPath("$.nextBillingAmount").isEmpty());
        send(BASE + "/cancel").andExpect(status().isOk());
        send(BASE + "/resume").andExpect(jsonPath("$.cancelScheduled").value(false));
        assertThat(jdbc.queryForObject("SELECT next_billing_at = current_period_end FROM subscription", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("환불 성공")
    void refund() throws Exception {
        start("fake-ok");

        send(BASE + "/refund")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.tier").value("FREE"));

        assertThat(payment().get("status")).isEqualTo("REFUNDED");
        assertThat(value("SELECT end_reason FROM subscription")).isEqualTo("REFUNDED");
        cycle.runOnce();
        assertThat(value("SELECT billing_key_cipher FROM billing_method")).isNull();
    }

    @Test
    @DisplayName("환불 조건 불충족은 409와 사유")
    void refundNotEligible() throws Exception {
        start("fake-ok");
        clock.advance(Duration.ofHours(168).plusSeconds(1));
        // access token은 만료됐으므로 서비스를 직접 부른다.
        assertThatThrownBy(() -> subscriptions.refund(member)).hasMessageContaining("기간");
        assertThat(value("SELECT status FROM subscription")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("결제사 거절은 ACTIVE로 되돌린다")
    void refundDeclined() throws Exception {
        start("fake-refund-decline");

        send(BASE + "/refund")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_REFUND_DECLINED"));

        assertThat(value("SELECT status FROM subscription")).isEqualTo("ACTIVE");
        assertThat(payment().get("refund_requested_at")).isNull();
    }

    @Test
    @DisplayName("환불 결과 불명은 202 REFUNDING")
    void refundUnknown() throws Exception {
        start("fake-refund-unknown");

        send(BASE + "/refund")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("REFUNDING"))
                .andExpect(jsonPath("$.tier").value("FREE"));
    }

    @Test
    @DisplayName("31번째 질문이 유료분 사용 시각을 적고 환불은 PAID_USAGE")
    void paidUsageBlocksRefund() throws Exception {
        start("fake-ok");
        OffsetDateTime at = OffsetDateTime.now(clock);
        for (int i = 0; i < 30; i++) {
            assertThat(quota.consume("price-chat", member, at)).isEmpty();
        }
        assertThat(payment().get("paid_used_at")).isNull();

        quota.consume("price-chat", member, at).orElseThrow().confirm();

        assertThat(payment().get("paid_used_at")).isNotNull();
        send(BASE + "/refund")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_REFUND_PAID_USAGE"));
    }

    @Test
    @DisplayName("유료분 시작과 환불이 겹치면 둘 중 하나만 성립한다")
    void paidUsageAndRefundRace() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                // 회원별 시작 제한(10분 10회)은 이 테스트의 대상이 아니다. 판마다 그 카운터만 비운다.
                redis.delete(redis.keys("auth:rl:subscription-card:*"));
                subscriptions.start(member, "fake-ok", TERMS);
                CountDownLatch go = new CountDownLatch(1);
                Future<Boolean> used = pool.submit(() -> {
                    go.await();
                    return limits.beginPaidUsage(member).isPresent();
                });
                Future<Boolean> refunded = pool.submit(() -> {
                    go.await();
                    try {
                        subscriptions.refund(member);
                        return true;
                    } catch (BusinessException e) {
                        return false;
                    }
                });
                go.countDown();

                assertThat(used.get(30, TimeUnit.SECONDS))
                        .as("round %d", round)
                        .isNotEqualTo(refunded.get(30, TimeUnit.SECONDS));
                if (!refunded.get()) {
                    // 다음 판을 위해 표시를 풀고 환불한다.
                    jdbc.update("UPDATE subscription_payment SET paid_hold_until = NULL");
                    subscriptions.refund(member);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("탈퇴하면 구독이 끝나고 빌링키가 지워지며 환불하지 않는다")
    void withdrawal() throws Exception {
        start("fake-ok");

        withdrawals.withdraw(member);

        assertThat(value("SELECT status FROM subscription")).isEqualTo("EXPIRED");
        assertThat(value("SELECT end_reason FROM subscription")).isEqualTo("WITHDRAWN");
        assertThat(payment().get("status")).isEqualTo("SUCCEEDED");
        cycle.runOnce();
        assertThat(value("SELECT billing_key_cipher FROM billing_method")).isNull();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM billing_method", Boolean.class))
                .isTrue();
    }

    @Test
    @DisplayName("탈퇴 때 빌링키 삭제가 장애로 실패하면 삭제 필요 표시가 남고 횟수를 세지 않는다")
    void withdrawalWithDeleteFailure() throws Exception {
        start("fake-delete-fail");

        withdrawals.withdraw(member);
        cycle.runOnce();

        assertThat(jdbc.queryForObject(
                        "SELECT delete_requested_at IS NOT NULL AND deleted_at IS NULL AND delete_attempts = 0"
                                + " FROM billing_method",
                        Boolean.class))
                .isTrue();
    }

    // ---------------------------------------------------------------- 주기 처리

    private LocalDateTime wallClock() {
        return LocalDateTime.ofInstant(clock.instant(), ClockConfig.KST);
    }

    /** access token은 그대로 두려고 시계 대신 행의 시각을 당긴다. */
    private void billingDueNow() {
        jdbc.update("UPDATE subscription SET next_billing_at = ?, lease_until = NULL", wallClock());
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    @Test
    @DisplayName("동시에 도는 주기 처리는 같은 갱신을 한 번만 청구하고 기간을 직전 끝에서 잇는다")
    void concurrentCyclesChargeOnce() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        billingDueNow();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                runs.add(pool.submit(() -> {
                    go.await();
                    cycle.runOnce();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> run : runs) {
                run.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(count("SELECT COUNT(*) FROM subscription_payment")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE status = 'SUCCEEDED'"))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'ACTIVE'"
                        + " AND current_period_end = TIMESTAMPADD(MONTH, 2, billing_anchor_at)"
                        + " AND current_period_start = TIMESTAMPADD(MONTH, 1, billing_anchor_at)"
                        + " AND next_billing_at = current_period_end AND benefit_until = current_period_end"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("갱신 거절 → PAST_DUE → 재시도 두 번 거절 → EXPIRED(PAYMENT_FAILED), 빌링키 삭제")
    void declineRetryExpire() throws Exception {
        start("fake-renew-decline").andExpect(status().isCreated());
        billingDueNow();
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'PAST_DUE' AND retry_count = 0"
                        + " AND benefit_until = TIMESTAMPADD(DAY, 3, past_due_since)"
                        + " AND next_billing_at = TIMESTAMPADD(DAY, 1, past_due_since)"))
                .isEqualTo(1);
        fetch(BASE)
                .andExpect(jsonPath("$.status").value("PAST_DUE"))
                .andExpect(jsonPath("$.tier").value("PLUS"));
        // 테스트 프로필은 메일이 꺼져 있다: 안내 행은 같은 트랜잭션에서 생기고 주기 처리가 MAIL_OFF로 닫는다.
        assertThat(count("SELECT COUNT(*) FROM subscription_notice WHERE kind = 'PAYMENT_FAILED' AND sequence_no = 2"
                        + " AND status = 'SKIPPED' AND result_code = 'MAIL_OFF' AND finished_at IS NOT NULL"))
                .isEqualTo(1);

        clock.advance(Duration.ofDays(1));
        cycle.runOnce();
        assertThat(count("SELECT COUNT(*) FROM subscription WHERE retry_count = 1"
                        + " AND next_billing_at = TIMESTAMPADD(DAY, 3, past_due_since)"))
                .isEqualTo(1);

        clock.advance(Duration.ofDays(2));
        cycle.runOnce();

        assertThat(value("SELECT status FROM subscription")).isEqualTo("EXPIRED");
        assertThat(value("SELECT end_reason FROM subscription")).isEqualTo("PAYMENT_FAILED");
        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE sequence_no = 2 AND status = 'FAILED'"))
                .isEqualTo(3);
        assertThat(value("SELECT billing_key_cipher FROM billing_method")).isNull();
        assertThat(jdbc.queryForList(
                        "SELECT CONCAT(kind, '/', status, '/', result_code) FROM subscription_notice ORDER BY id",
                        String.class))
                .containsExactly("PAYMENT_FAILED/SKIPPED/MAIL_OFF", "ENDED_PAYMENT_FAILED/SKIPPED/MAIL_OFF");
    }

    @Test
    @DisplayName("결제 실패 안내 SQL: 같은 회차·종류는 한 행, 시각·임대를 지켜 가져가고, 대상 조회는 회원·카드·다시 구독 여부를 읽는다")
    void noticeSql() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        long sub = Long.parseLong(value("SELECT id FROM subscription"));
        LocalDateTime now = wallClock();

        mapper.insertNotice(sub, 2, NoticeKind.PAYMENT_FAILED, now);
        mapper.insertNotice(sub, 2, NoticeKind.PAYMENT_FAILED, now.plusMinutes(1));
        mapper.insertNotice(sub, 2, NoticeKind.ENDED_PAYMENT_FAILED, now);
        assertThat(count("SELECT COUNT(*) FROM subscription_notice WHERE status = 'PENDING' AND attempts = 0"))
                .isEqualTo(2);

        assertThat(mapper.lockDueNotice(now.minusSeconds(1))).isEmpty();
        NoticeRow first = mapper.lockDueNotice(now).orElseThrow();
        assertThat(first.type()).isEqualTo(NoticeKind.PAYMENT_FAILED);
        assertThat(first.sequenceNo()).isEqualTo(2);
        mapper.leaseNotice(first.id(), now.plusMinutes(3));
        NoticeRow second = mapper.lockDueNotice(now).orElseThrow();
        assertThat(second.type()).isEqualTo(NoticeKind.ENDED_PAYMENT_FAILED);
        mapper.leaseNotice(second.id(), now.plusMinutes(3));
        assertThat(mapper.lockDueNotice(now)).isEmpty();

        assertThat(mapper.finishNotice(second.id(), "SKIPPED", "STATE_CHANGED", now))
                .isEqualTo(1);
        assertThat(mapper.finishNotice(second.id(), "SENT", "ACCEPTED", now)).isZero();
        mapper.retryNotice(first.id(), now.plusMinutes(10), now);
        assertThat(mapper.lockDueNotice(now.plusMinutes(5))).isEmpty();
        assertThat(mapper.lockDueNotice(now.plusMinutes(10)))
                .hasValueSatisfying(row -> assertThat(row.attempts()).isEqualTo(1));

        NoticeTarget target = mapper.noticeTarget(sub).orElseThrow();
        assertThat(target.memberId()).isEqualTo(member);
        assertThat(target.memberStatus()).isEqualTo("ACTIVE");
        assertThat(target.email()).isEqualTo("sub-one@example.com");
        assertThat(target.subscriptionStatus()).isEqualTo("ACTIVE");
        assertThat(target.cardLast4()).isEqualTo("789*");
        assertThat(target.otherLive()).isFalse();
        assertThat(target.toString()).doesNotContain("sub-one@example.com");

        jdbc.update(
                "UPDATE subscription SET status = 'EXPIRED', end_reason = 'PAYMENT_FAILED', ended_at = NOW(6),"
                        + " next_billing_at = NULL WHERE id = ?",
                sub);
        start("fake-ok").andExpect(status().isCreated());
        assertThat(mapper.noticeTarget(sub)).hasValueSatisfying(again -> {
            assertThat(again.endReason()).isEqualTo("PAYMENT_FAILED");
            assertThat(again.otherLive()).isTrue();
        });
    }

    @Test
    @DisplayName("갱신 금액은 마지막으로 승인돼 남은 결제의 금액이고, 그런 결제가 없으면 설정값이다")
    void renewalUsesLatestPaidAmount() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        long subscription = jdbc.queryForObject("SELECT id FROM subscription", Long.class);
        jdbc.update("UPDATE subscription_payment SET amount = 770");
        assertThat(mapper.findLatestPaidAmount(subscription)).contains(770);

        billingDueNow();
        cycle.runOnce();

        assertThat(count("SELECT amount FROM subscription_payment WHERE sequence_no = 2"))
                .isEqualTo(770);
        jdbc.update("UPDATE subscription_payment SET status = 'REFUNDED'");
        assertThat(mapper.findLatestPaidAmount(subscription)).isEmpty();
        assertThat(mapper.renewalAmount(subscription, 990)).isEqualTo(990);
    }

    @Test
    @DisplayName("PAST_DUE 재시도 금액은 더 높은 회차의 거절된 결제 행을 보지 않고 마지막 승인 금액이다")
    void pastDueRetryIgnoresDeclinedRows() throws Exception {
        start("fake-renew-decline").andExpect(status().isCreated());
        long subscription = jdbc.queryForObject("SELECT id FROM subscription", Long.class);
        jdbc.update("UPDATE subscription_payment SET amount = 770");
        billingDueNow();
        cycle.runOnce();
        assertThat(value("SELECT status FROM subscription")).isEqualTo("PAST_DUE");
        // 거절된 행이 계산에 섞이면 드러나도록 금액을 다르게 둔다.
        assertThat(jdbc.update("UPDATE subscription_payment SET amount = 1234 WHERE status = 'FAILED'"))
                .isEqualTo(1);
        assertThat(mapper.findLatestPaidAmount(subscription)).contains(770);

        clock.advance(Duration.ofDays(1));
        cycle.runOnce();

        assertThat(count("SELECT amount FROM subscription_payment WHERE sequence_no = 2 AND attempt_no = 2"))
                .isEqualTo(770);
    }

    @Test
    @DisplayName("갱신 금액은 승인된 회차가 여럿이면 가장 마지막 회차의 금액이다")
    void latestPaidAmountIsOfHighestSequence() throws Exception {
        long subscription = subscriptionWithThreePaidAmounts();

        assertThat(mapper.findLatestPaidAmount(subscription)).contains(1_200);
    }

    @Test
    @DisplayName("갱신 금액은 마지막 회차를 환불했으면 그 앞 승인 회차의 금액이다")
    void latestPaidAmountSkipsRefundedSequence() throws Exception {
        long subscription = subscriptionWithThreePaidAmounts();
        jdbc.update("UPDATE subscription_payment SET status = 'REFUNDED' WHERE sequence_no = 3");

        assertThat(mapper.findLatestPaidAmount(subscription)).contains(770);
    }

    /** 1회차 990, 2회차 770, 3회차 1,200. 삽입 순서에 기대지 않도록 3회차를 2회차보다 먼저 넣는다. */
    private long subscriptionWithThreePaidAmounts() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        long subscription = jdbc.queryForObject("SELECT id FROM subscription", Long.class);
        paid(subscription, 3, 1_200);
        paid(subscription, 2, 770);
        return subscription;
    }

    private void paid(long subscription, int sequenceNo, int amount) {
        String orderNo = "sub-paid-" + sequenceNo;
        mapper.insertPayment(subscription, sequenceNo, 1, orderNo, amount, wallClock());
        assertThat(mapper.succeed(orderNo, "key-" + sequenceNo, wallClock(), wallClock()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("갱신 결과 불명은 5분 뒤 조회로 맞춘다")
    void renewalUnknownIsReconciled() throws Exception {
        start("fake-renew-unknown").andExpect(status().isCreated());
        billingDueNow();
        cycle.runOnce();
        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE status = 'UNKNOWN'"))
                .isEqualTo(1);

        clock.advance(Duration.ofMinutes(5));
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE status = 'SUCCEEDED'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("해지 예약 만료, 멈춘 PENDING 정리, 환불 결과 불명 되돌림")
    void expiryStalePendingAndRefund() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        send(BASE + "/cancel").andExpect(status().isOk());
        jdbc.update("UPDATE subscription SET current_period_end = ?", wallClock());
        cycle.runOnce();
        assertThat(value("SELECT end_reason FROM subscription")).isEqualTo("CANCELED");

        jdbc.update(
                "INSERT INTO subscription (member_id, plan_code, status, created_at, updated_at)"
                        + " VALUES (?, 'plus-monthly', 'PENDING', ?, ?)",
                member,
                wallClock().minusMinutes(6),
                wallClock());
        cycle.runOnce();
        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'FAILED'"))
                .isEqualTo(1);

        start("fake-refund-unknown").andExpect(status().isCreated());
        send(BASE + "/refund").andExpect(status().isAccepted());
        clock.advance(Duration.ofMinutes(5));
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'ACTIVE'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE refund_requested_at IS NOT NULL"
                        + " AND status = 'SUCCEEDED' AND failure_code IS NULL"))
                .isZero();
    }

    @Test
    @DisplayName("회원 탓이 아닌 갱신 실패는 상태를 두고 1시간 뒤로 미루며 결제 내역에 없다")
    void merchantFaultIsStoredAndHidden() throws Exception {
        start("fake-renew-merchant").andExpect(status().isCreated());
        billingDueNow();
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'ACTIVE' AND past_due_since IS NULL"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT next_billing_at FROM subscription", LocalDateTime.class))
                .isEqualTo(wallClock().plusHours(1));
        assertThat(value("SELECT failure_kind FROM subscription_payment WHERE status = 'FAILED'"))
                .isEqualTo("MERCHANT");
        fetch(BASE + "/payments").andExpect(jsonPath("$.payments.length()").value(1));
    }

    @Test
    @DisplayName("원인 모름으로 닫은 결제는 다시 열 수 있고 결제 내역에 없다")
    void unconfirmedPaymentIsClosedAndReopened() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        jdbc.update(
                "INSERT INTO subscription_payment (subscription_id, sequence_no, attempt_no, order_no, amount,"
                        + " status, requested_at, created_at, updated_at)"
                        + " SELECT id, 2, 1, 'sub-missing-order', 990, 'UNKNOWN', ?, ?, ? FROM subscription",
                wallClock().minusMinutes(6),
                wallClock(),
                wallClock());

        cycle.runOnce();

        assertThat(value("SELECT failure_kind FROM subscription_payment WHERE order_no = 'sub-missing-order'"))
                .isEqualTo("UNCONFIRMED");
        fetch(BASE + "/payments").andExpect(jsonPath("$.payments.length()").value(1));
        long subscriptionId = jdbc.queryForObject("SELECT id FROM subscription", Long.class);
        long paymentId = mapper.attempts(subscriptionId, 2).getFirst().id();
        assertThat(mapper.reopen(paymentId, wallClock())).isEqualTo(1);
        assertThat(mapper.attempts(subscriptionId, 2).getFirst().status()).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("탈퇴 뒤 승인된 갱신은 환불 요청만 남은 상태에서도 다시 보내 환불한다")
    void interruptedAutoRefundIsResent() throws Exception {
        start("fake-renew-unknown").andExpect(status().isCreated());
        billingDueNow();
        cycle.runOnce();
        withdrawals.withdraw(member);
        // 환불 요청을 적고 취소를 보내기 전에 멈춘 상태.
        jdbc.update("UPDATE subscription_payment SET refund_requested_at = ? WHERE status = 'UNKNOWN'", wallClock());

        clock.advance(Duration.ofMinutes(5));
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE status = 'REFUNDED'"
                        + " AND refund_attempts = 0 AND refunded_at IS NOT NULL"))
                .isEqualTo(1);
    }

    @ParameterizedTest(name = "{0} → refund_attempts {1}")
    @CsvSource({"fake-refund-unknown, 0", "fake-refund-decline, 1"})
    @DisplayName("자동 환불의 취소는 장애면 횟수를 세지 않고 거절이면 센다")
    void autoRefundAttemptsAreStored(String authKey, int attempts) throws Exception {
        start(authKey).andExpect(status().isCreated());
        // 승인 응답을 잃은 채 탈퇴한 상태. 결제사 조회는 DONE이다.
        jdbc.update(
                "UPDATE subscription_payment SET status = 'UNKNOWN', requested_at = ?",
                wallClock().minusMinutes(6));
        withdrawals.withdraw(member);

        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE status = 'UNKNOWN'"
                        + " AND refund_requested_at IS NOT NULL AND refund_attempts = " + attempts))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("한 달 넘게 밀린 갱신은 승인 시각을 새 기준으로 한 번만 청구한다")
    void overduePeriodsAreSkipped() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        jdbc.update(
                "UPDATE subscription SET billing_anchor_at = ?, current_period_end = ?, benefit_until = ?,"
                        + " next_billing_at = ?",
                wallClock().minusMonths(3),
                wallClock().minusMonths(2),
                wallClock().minusMonths(2),
                wallClock().minusMonths(2));

        cycle.runOnce();
        clock.advance(Duration.ofMinutes(5));
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription_payment")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM subscription WHERE billing_anchor_sequence = 1"
                        + " AND current_period_start = billing_anchor_at"
                        + " AND current_period_end = TIMESTAMPADD(MONTH, 1, billing_anchor_at)"
                        + " AND next_billing_at = current_period_end AND benefit_until = current_period_end"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("혜택이 끝나고 10일 뒤에 승인된 갱신은 승인 시각부터 한 달이고 DB의 기준일·회차가 바뀐다")
    void lateRenewalRestartsPeriod() throws Exception {
        start("fake-ok").andExpect(status().isCreated());
        LocalDateTime lapsed = wallClock().minusDays(10);
        jdbc.update(
                "UPDATE subscription SET billing_anchor_at = ?, current_period_end = ?, benefit_until = ?,"
                        + " next_billing_at = ?",
                lapsed.minusMonths(1),
                lapsed,
                lapsed,
                lapsed);

        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription WHERE billing_anchor_sequence = 1"
                        + " AND current_period_start = billing_anchor_at"
                        + " AND current_period_end = TIMESTAMPADD(MONTH, 1, billing_anchor_at)"
                        + " AND next_billing_at = current_period_end AND benefit_until = current_period_end"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT billing_anchor_at FROM subscription", LocalDateTime.class))
                .isAfter(lapsed.plusDays(9));
    }

    @ParameterizedTest(name = "유예 중 {0}번 질문 → 새 결제에 사용 기록 {1}")
    @CsvSource({"30, false", "31, true"})
    @DisplayName("유예 중에 쓴 유료분은 재시도 승인 때 새 결제로 옮겨 환불을 막는다")
    void paidUsageDuringGraceIsCarried(int questions, boolean carried) throws Exception {
        start("fake-renew-decline").andExpect(status().isCreated());
        // 첫 기간이 방금 끝난 상태.
        jdbc.update(
                "UPDATE subscription SET billing_anchor_at = ?, current_period_end = ?, benefit_until = ?,"
                        + " next_billing_at = ?",
                wallClock().minusMonths(1),
                wallClock(),
                wallClock(),
                wallClock());
        cycle.runOnce();
        assertThat(value("SELECT status FROM subscription")).isEqualTo("PAST_DUE");

        OffsetDateTime at = OffsetDateTime.now(clock);
        for (int i = 0; i < questions; i++) {
            quota.consume("price-chat", member, at).ifPresent(AiDailyLimits.PaidUsage::confirm);
        }
        mockMvc.perform(put(BASE + "/payment-method")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authKey\":\"fake-ok\"}"))
                .andExpect(status().isOk());
        // 진행 중 표시가 끝난 뒤의 재시도. access token이 살아 있도록 시계는 조금만 옮긴다.
        clock.advance(Duration.ofMinutes(5));
        billingDueNow();
        cycle.runOnce();

        assertThat(value("SELECT status FROM subscription")).isEqualTo("ACTIVE");
        assertThat(count("SELECT COUNT(*) FROM subscription_payment WHERE sequence_no = 2 AND status = 'SUCCEEDED'"
                        + " AND paid_used_at IS NOT NULL"))
                .isEqualTo(carried ? 1 : 0);
        fetch(BASE).andExpect(jsonPath("$.refund.available").value(!carried));
    }

    @Test
    @DisplayName("기간 끝 40일 뒤에야 거절되고 하루 뒤 승인되면 승인 시각부터 한 달이다")
    void lateFirstDeclineRestartsPeriod() throws Exception {
        start("fake-renew-decline").andExpect(status().isCreated());
        LocalDateTime lapsed = wallClock().minusDays(40);
        jdbc.update(
                "UPDATE subscription SET billing_anchor_at = ?, current_period_end = ?, benefit_until = ?,"
                        + " next_billing_at = ?",
                lapsed.minusMonths(1),
                lapsed,
                lapsed,
                lapsed);
        cycle.runOnce();
        mockMvc.perform(put(BASE + "/payment-method")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authKey\":\"fake-ok\"}"))
                .andExpect(status().isOk());
        // 진행 중 표시가 끝난 뒤의 재시도. access token이 살아 있도록 시계는 조금만 옮긴다.
        clock.advance(Duration.ofMinutes(5));
        billingDueNow();
        cycle.runOnce();

        assertThat(count("SELECT COUNT(*) FROM subscription WHERE status = 'ACTIVE' AND billing_anchor_sequence = 1"
                        + " AND current_period_start = billing_anchor_at AND next_billing_at = current_period_end"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT current_period_start FROM subscription", LocalDateTime.class))
                .isEqualTo(wallClock());
    }

    @Test
    @DisplayName("카드 변경, 결제 내역, PAST_DUE 해지 API")
    void newEndpoints() throws Exception {
        start("fake-renew-decline").andExpect(status().isCreated());
        billingDueNow();
        cycle.runOnce();

        mockMvc.perform(put(BASE + "/payment-method")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authKey\":\"fake-ok\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.status").value("PAST_DUE"))
                .andExpect(jsonPath("$.card.last4").value("789*"));
        assertThat(count("SELECT COUNT(*) FROM billing_method WHERE delete_requested_at IS NULL"))
                .isEqualTo(1);

        fetch(BASE + "/payments")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.length()").value(2))
                .andExpect(jsonPath("$.payments[0].sequence").value(2))
                .andExpect(jsonPath("$.payments[0].status").value("FAILED"))
                .andExpect(jsonPath("$.payments[1].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.payments[0].orderNo").doesNotExist());
        mockMvc.perform(get(BASE + "/payments")).andExpect(status().isUnauthorized());

        send(BASE + "/cancel")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPIRED"));
        assertThat(value("SELECT end_reason FROM subscription")).isEqualTo("CANCELED");
        cycle.runOnce();
        assertThat(count("SELECT COUNT(*) FROM billing_method WHERE billing_key_cipher IS NOT NULL"))
                .isZero();
    }
}
