package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Due;
import com.agrihungry.auth.oauth.FakeRevocationServer.Reply;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.member.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * SCRUM-27 2단계: outbox 작업자({@link ProviderRevocationWorker})를 실제 MySQL과 loopback 가짜 제공자({@link FakeRevocationServer})로 검증한다. 실제
 * Google·네이버에 접속하지 않는다. 앱의 작업자 빈은 꺼져 있고(기본) 테스트가 실제 클라이언트·암호화로 직접 만든다. 시계는 {@link MutableClock}.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class ProviderRevocationWorkerIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-12-08T01:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final String PREFIX = "rvw-";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] JWT = random(45);
    private static final byte[] KEY_1 = random(32);
    private static final String NAVER_ID = "fake-naver-id-" + UUID.randomUUID();
    private static final String NAVER_SECRET = "fake-naver-secret-" + UUID.randomUUID();

    @Autowired
    private ProviderRevocationOutboxMapper mapper;

    @Autowired
    private ProviderRevocationOutbox outbox;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MutableClock clock;

    @Autowired
    private ApplicationContext context;

    private final ProviderTokenCipher cipher = new ProviderTokenCipher(Map.of(1, KEY_1), 1, JWT);
    private FakeRevocationServer server;
    private ProviderRevocationWorker worker;
    private final List<String> secrets = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        clock.setTo(T0);
        server = new FakeRevocationServer();
        worker = newWorker();
        deleteRows();
    }

    @AfterEach
    void tearDown() {
        server.close();
        clock.reset();
        deleteRows();
    }

    @Test
    @DisplayName("기본 설정: 작업자·스케줄러·설정 빈 없이 기동하고 기록 빈만 있다")
    void disabledByDefault() {
        assertThat(context.getBeanProvider(ProviderRevocationWorker.class).getIfAvailable())
                .isNull();
        assertThat(context.getBeanProvider(ProviderRevocationWorkerScheduler.class)
                        .getIfAvailable())
                .isNull();
        assertThat(context.getBeanProvider(ProviderRevocationProperties.class).getIfAvailable())
                .isNull();
        assertThat(context.getBean(ProviderRevocationOutbox.class)).isNotNull();
    }

    @Test
    @DisplayName("성공: Google·네이버 정확한 폐기 요청 뒤 DONE, 암호문·키 버전·임대 지움. 다시 실행해도 호출 없음, 로그에 비밀 없음")
    void successClearsCiphertext(CapturedOutput output) {
        long google = pending(101, SocialProvider.GOOGLE, "g-sub", T0);
        long naver = pending(102, SocialProvider.NAVER, "n-sub", T0);

        assertThat(worker.processDue(10)).isEqualTo(2);

        assertThat(server.requests())
                .extracting(FakeRevocationServer.Request::path, FakeRevocationServer.Request::form)
                .containsExactly(
                        tuple("/revoke", Map.of("token", secret(0))),
                        tuple(
                                "/oauth2/revoke",
                                Map.of(
                                        "client_id",
                                        NAVER_ID,
                                        "client_secret",
                                        NAVER_SECRET,
                                        "token",
                                        secret(1),
                                        "token_type_hint",
                                        "access_token")));
        for (long id : new long[] {google, naver}) {
            Map<String, Object> row = row(id);
            assertThat(row.get("status")).isEqualTo("DONE");
            assertThat(row.get("attempts")).isEqualTo(1);
            assertThat(row)
                    .containsEntry("token_ciphertext", null)
                    .containsEntry("key_version", null)
                    .containsEntry("claim_token", null)
                    .containsEntry("lease_until", null)
                    .containsEntry("next_attempt_at", null)
                    .containsEntry("last_error", null);
        }

        clock.advance(Duration.ofHours(1));
        assertThat(worker.processDue(10)).isZero();
        assertThat(server.requests()).hasSize(2);
        assertNoSecrets(output, "g-sub", "n-sub");
    }

    @Test
    @DisplayName("재시도: 5xx는 1·2·4·8·16분 백오프, 처리 시각 전에는 호출 없음, 6번째 실패에서 TERMINAL(RETRIES_EXHAUSTED)")
    void retryBackoffAndCap() {
        server.defaultStatus = 503;
        long id = pending(201, SocialProvider.GOOGLE, "retry-sub", T0);

        worker.processDue(5);
        assertThat(row(id)).containsEntry("status", "PENDING").containsEntry("last_error", "RETRYABLE");
        assertThat(row(id).get("token_ciphertext")).isNotNull();
        for (int attempts = 1; attempts <= 5; attempts++) {
            Duration delay = Duration.ofMinutes(1L << (attempts - 1));
            assertThat(row(id).get("attempts")).isEqualTo(attempts);
            assertThat(row(id).get("next_attempt_at"))
                    .isEqualTo(kst(clock.instant().plus(delay)));

            clock.advance(delay.minusSeconds(1));
            assertThat(worker.processDue(5)).isZero();
            assertThat(server.requests()).hasSize(attempts);
            clock.advance(Duration.ofSeconds(1));
            assertThat(worker.processDue(5)).isEqualTo(1);
            assertThat(server.requests()).hasSize(attempts + 1);
        }

        assertThat(row(id))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "RETRIES_EXHAUSTED")
                .containsEntry("attempts", 6)
                .containsEntry("token_ciphertext", null);
        clock.advance(Duration.ofMinutes(30));
        assertThat(worker.processDue(5)).isZero();
        assertThat(server.count(secret(0))).isEqualTo(6);
    }

    @Test
    @DisplayName("보관 상한: M-16 수령 시각 + 50분이 되면 재시도 대신 TERMINAL(EXPIRED_UNCONFIRMED), 호출 없음")
    void retryEndsAtRetention() {
        server.defaultStatus = 500;
        long id = pending(301, SocialProvider.NAVER, "late-sub", T0.minus(Duration.ofMinutes(49)));

        worker.processDue(5);
        assertThat(row(id)).containsEntry("status", "PENDING");
        clock.advance(Duration.ofMinutes(1)); // 수령 + 50분, 다음 처리 시각과 같다.
        assertThat(worker.processDue(5)).isZero();

        assertThat(row(id))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("token_ciphertext", null)
                .containsEntry("key_version", null)
                .containsEntry("next_attempt_at", null);
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    @DisplayName("보관 상한 정리는 가져가기와 별개: 대기·임대 중·HELD_REJOINED 모두 암호문을 지우고 호출하지 않는다. 옛 임대의 결과는 0행")
    void retentionClearsEveryState() {
        long expiredPending = pending(401, SocialProvider.GOOGLE, "old-sub", T0.minus(Duration.ofMinutes(51)));
        long held = pending(402, SocialProvider.GOOGLE, "held-sub", T0);
        rejoin(SocialProvider.GOOGLE, "held-sub");
        assertThat(worker.processDue(5)).isEqualTo(1); // 만료 행은 가져가지 않고 정리만, held만 가져간다.
        assertThat(row(expiredPending))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("token_ciphertext", null);
        assertThat(row(held)).containsEntry("status", "HELD_REJOINED");
        assertThat(row(held).get("token_ciphertext")).isNotNull();

        clock.advance(Duration.ofMinutes(49).plusSeconds(30));
        long inFlight = pending(403, SocialProvider.NAVER, "flight-sub", T0);
        byte[] staleOwner = claimLikeCrashedWorker(inFlight);
        clock.advance(Duration.ofSeconds(30)); // T0 + 50분: 임대(1분)는 아직 유효하다.
        assertThat(worker.processDue(5)).isZero();

        assertThat(row(held))
                .containsEntry("status", "HELD_REJOINED")
                .containsEntry("last_error", "REJOINED")
                .containsEntry("token_ciphertext", null)
                .containsEntry("key_version", null);
        assertThat(row(inFlight))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("token_ciphertext", null)
                .containsEntry("claim_token", null);
        assertThat(finishAs(inFlight, staleOwner)).isZero();
        assertThat(server.requests()).isEmpty();
    }

    @Test
    @DisplayName("임대 회수: 죽은 작업자의 임대가 끝나기 전에는 건너뛰고, 끝나면 회수해 처리한다. 죽은 소유자의 결과 기록은 0행")
    void expiredLeaseRecovered() {
        long id = pending(501, SocialProvider.GOOGLE, "lease-sub", T0);
        byte[] crashed = claimLikeCrashedWorker(id);

        clock.advance(LEASE);
        assertThat(worker.processDue(5)).isZero(); // lease_until < now 일 때만 회수(같은 시각은 아직 임대 중).
        clock.advance(Duration.ofNanos(1_000));
        assertThat(worker.processDue(5)).isEqualTo(1);

        assertThat(row(id)).containsEntry("status", "DONE").containsEntry("attempts", 2);
        assertThat(finishAs(id, crashed)).isZero();
        assertThat(row(id)).containsEntry("status", "DONE");
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    @DisplayName("늦은 소유자: 임대가 끝나 다른 작업자가 새 claim_token으로 가져간 뒤 옛 작업자의 200 결과는 반영되지 않는다")
    void lateOwnerCannotFinalize(CapturedOutput output) throws Exception {
        long id = pending(601, SocialProvider.GOOGLE, "late-owner", T0);
        CountDownLatch arrivedA = new CountDownLatch(1);
        CountDownLatch gateA = new CountDownLatch(1);
        CountDownLatch arrivedB = new CountDownLatch(1);
        CountDownLatch gateB = new CountDownLatch(1);
        server.enqueue(Reply.gated(200, arrivedA, gateA), Reply.gated(503, arrivedB, gateB));
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = threads.submit(() -> worker.processDue(1));
            assertThat(arrivedA.await(20, TimeUnit.SECONDS)).isTrue();
            byte[] ownerA = (byte[]) row(id).get("claim_token");

            clock.advance(LEASE.plusSeconds(1));
            Future<Integer> b = threads.submit(() -> newWorker().processDue(1));
            assertThat(arrivedB.await(20, TimeUnit.SECONDS)).isTrue();
            byte[] ownerB = (byte[]) row(id).get("claim_token");
            assertThat(ownerB).isNotEqualTo(ownerA);
            assertThat(row(id)).containsEntry("status", "IN_FLIGHT").containsEntry("attempts", 2);

            gateA.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(row(id)).containsEntry("status", "IN_FLIGHT");
            assertThat((byte[]) row(id).get("claim_token")).isEqualTo(ownerB);
            assertThat(row(id).get("token_ciphertext")).isNotNull();

            gateB.countDown();
            assertThat(b.get(20, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            gateA.countDown();
            gateB.countDown();
            threads.shutdownNow();
        }
        assertThat(row(id))
                .containsEntry("status", "PENDING")
                .containsEntry("last_error", "RETRYABLE")
                .containsEntry("attempts", 2)
                .containsEntry("claim_token", null);
        assertThat(output).contains("provider revocation lease lost");
        assertThat(server.count(secret(0))).isEqualTo(2);
    }

    @Test
    @DisplayName("동시성: 두 작업자(인스턴스)가 동시에 돌아도 각 행은 한 번만 호출되고 모두 DONE")
    void twoWorkersShareRowsWithoutDuplicates() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ids.add(pending(700 + i, i % 2 == 0 ? SocialProvider.GOOGLE : SocialProvider.NAVER, "c-" + i, T0));
        }
        server.delayMillis = 30;
        ProviderRevocationWorker other = newWorker();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = threads.submit(() -> {
                start.await();
                return worker.processDue(20);
            });
            Future<Integer> b = threads.submit(() -> {
                start.await();
                return other.processDue(20);
            });
            start.countDown();
            assertThat(a.get(60, TimeUnit.SECONDS) + b.get(60, TimeUnit.SECONDS))
                    .isEqualTo(12);
        } finally {
            threads.shutdownNow();
        }
        assertThat(server.requests()).hasSize(12);
        for (int i = 0; i < 12; i++) {
            assertThat(server.count(secret(i))).as("calls per row").isEqualTo(1);
        }
        assertThat(ids).allSatisfy(id -> assertThat(row(id)).containsEntry("status", "DONE"));
    }

    @Test
    @DisplayName("SKIP LOCKED: 다른 트랜잭션이 잠근 행은 기다리지 않고 건너뛴다")
    void lockedRowSkipped() throws Exception {
        long locked = pending(801, SocialProvider.GOOGLE, "locked-sub", T0);
        long free = pending(802, SocialProvider.GOOGLE, "free-sub", T0);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> tx.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT id FROM provider_revocation_outbox WHERE id = ? FOR UPDATE", locked);
            holding.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        try {
            assertThat(holding.await(20, TimeUnit.SECONDS)).isTrue();
            int claimed =
                    CompletableFuture.supplyAsync(() -> worker.processDue(5)).get(20, TimeUnit.SECONDS);
            assertThat(claimed).isEqualTo(1);
        } finally {
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        }
        assertThat(row(free)).containsEntry("status", "DONE");
        assertThat(row(locked)).containsEntry("status", "PENDING").containsEntry("attempts", 0);
        assertThat(worker.processDue(5)).isEqualTo(1);
        assertThat(row(locked)).containsEntry("status", "DONE");
    }

    @Test
    @DisplayName("키: 다른 키·없는 버전·다른 회원 AAD·형식 오류는 호출 없이 TERMINAL(KEY_UNAVAILABLE), 암호문 지움, 로그에 비밀 없음")
    void unreadableCiphertextNeverCalls(CapturedOutput output) {
        ProviderTokenCipher otherKey = new ProviderTokenCipher(Map.of(1, random(32)), 1, JWT);
        ProviderTokenCipher missingVersion = new ProviderTokenCipher(Map.of(2, random(32)), 2, JWT);
        List<Long> ids = List.of(
                record(901, SocialProvider.GOOGLE, "k1", otherKey.encrypt(SocialProvider.GOOGLE, 901, token())),
                record(902, SocialProvider.NAVER, "k2", missingVersion.encrypt(SocialProvider.NAVER, 902, token())),
                record(903, SocialProvider.GOOGLE, "k3", cipher.encrypt(SocialProvider.GOOGLE, 999, token())),
                record(904, SocialProvider.NAVER, "k4", cipher.encrypt(SocialProvider.GOOGLE, 904, token())),
                record(905, SocialProvider.GOOGLE, "k5", "v1:AAAAAAAAAAAAAAAA:AAAA"));

        assertThat(worker.processDue(10)).isEqualTo(5);

        assertThat(server.requests()).isEmpty();
        assertThat(ids)
                .allSatisfy(id -> assertThat(row(id))
                        .containsEntry("status", "TERMINAL")
                        .containsEntry("last_error", "KEY_UNAVAILABLE")
                        .containsEntry("token_ciphertext", null)
                        .containsEntry("key_version", null));
        assertNoSecrets(output, "k1", "k2", "k3", "k4", "k5");
    }

    @Test
    @DisplayName("재가입: 같은 제공자·subject의 다른 활성 회원이 있으면 호출 없이 HELD_REJOINED(암호문 유지, 다시 가져가지 않음)")
    void rejoinedAccountHeld(CapturedOutput output) {
        long id = pending(1001, SocialProvider.GOOGLE, "rejoin-sub", T0);
        unlinked(SocialProvider.GOOGLE, "rejoin-sub");
        rejoin(SocialProvider.GOOGLE, "rejoin-sub");

        assertThat(worker.processDue(5)).isEqualTo(1);
        assertThat(row(id))
                .containsEntry("status", "HELD_REJOINED")
                .containsEntry("last_error", "REJOINED")
                .containsEntry("claim_token", null)
                .containsEntry("lease_until", null);
        assertThat(row(id).get("token_ciphertext")).isNotNull();
        clock.advance(Duration.ofMinutes(10));
        assertThat(worker.processDue(5)).isZero();
        assertThat(server.requests()).isEmpty();
        assertNoSecrets(output, "rejoin-sub");
    }

    @Test
    @DisplayName("재가입 대조군: 끝 공백·대소문자만 다른 subject, 다른 제공자, 해제된 연결, 탈퇴 회원 자신의 연결은 막지 않는다")
    void rejoinCheckIsExact() {
        long id = pending(1101, SocialProvider.GOOGLE, "Exact-sub", T0);
        unlinked(SocialProvider.GOOGLE, "Exact-sub");
        rejoin(SocialProvider.GOOGLE, "Exact-sub ");
        rejoin(SocialProvider.GOOGLE, "exact-sub");
        rejoin(SocialProvider.NAVER, "Exact-sub");

        assertThat(worker.processDue(5)).isEqualTo(1);

        assertThat(row(id)).containsEntry("status", "DONE");
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    @DisplayName("NEEDS_REAUTH: 암호문 없는 행은 가져가지 않고 제공자를 부르지 않는다")
    void needsReauthNeverCalls() {
        tx.executeWithoutResult(status -> outbox.recordNeedsReauth(1201, SocialProvider.NAVER, "nr-sub"));
        long id = id(1201, SocialProvider.NAVER);

        for (int i = 0; i < 3; i++) {
            assertThat(worker.processDue(5)).isZero();
            clock.advance(Duration.ofHours(1));
        }

        assertThat(row(id))
                .containsEntry("status", "NEEDS_REAUTH")
                .containsEntry("attempts", 0)
                .containsEntry("token_ciphertext", null)
                .containsEntry("token_issued_at", null)
                .containsEntry("last_error", null);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    @DisplayName("백오프 값: 1·2·4·8·16분")
    void backoffValues() {
        assertThat(IntStream.rangeClosed(1, 5).mapToObj(ProviderRevocationWorker::backoff))
                .containsExactly(
                        Duration.ofMinutes(1),
                        Duration.ofMinutes(2),
                        Duration.ofMinutes(4),
                        Duration.ofMinutes(8),
                        Duration.ofMinutes(16));
        assertThat(ProviderRevocationWorker.TOKEN_RETENTION).isEqualTo(Duration.ofMinutes(50));
        assertThat(ProviderRevocationWorker.MAX_ATTEMPTS).isEqualTo(6);
    }

    @Test
    @DisplayName("호출자 트랜잭션 안에서 부르면 정리·가져가기 전에 거부한다: 행 그대로, 제공자 호출 0. 트랜잭션 밖 호출은 정상")
    void rejectsCallerTransaction() {
        long id = pending(1301, SocialProvider.GOOGLE, "tx-sub", T0);
        long expired = pending(1302, SocialProvider.GOOGLE, "tx-old", T0.minus(Duration.ofMinutes(51)));

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> worker.processDue(5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside a transaction");

        assertThat(row(id))
                .containsEntry("status", "PENDING")
                .containsEntry("attempts", 0)
                .containsEntry("claim_token", null);
        assertThat(row(expired)).containsEntry("status", "PENDING");
        assertThat(row(expired).get("token_ciphertext")).isNotNull();
        assertThat(server.requests()).isEmpty();

        assertThat(worker.processDue(5)).isEqualTo(1);
        assertThat(row(id)).containsEntry("status", "DONE");
        assertThat(row(expired)).containsEntry("status", "TERMINAL");
    }

    @Test
    @DisplayName("보내기 직전 확인: 가져간 뒤 다른 작업자가 새 claim_token으로 회수했으면 보내지 않고 새 소유자 상태를 건드리지 않는다")
    void lostClaimBeforeSendSkipsRequest() {
        long id = pending(1401, SocialProvider.GOOGLE, "lost-sub", T0);
        byte[] newOwner = random(16);
        ProviderRevocationOutboxMapper interfering = interferingBeforeSend(() -> jdbc.update(
                "UPDATE provider_revocation_outbox SET claim_token = ?, attempts = attempts + 1 WHERE id = ?",
                newOwner,
                id));

        assertThat(newWorker(interfering).processDue(5)).isEqualTo(1);

        assertThat(server.requests()).isEmpty();
        assertThat(row(id)).containsEntry("status", "IN_FLIGHT").containsEntry("attempts", 2);
        assertThat((byte[]) row(id).get("claim_token")).isEqualTo(newOwner);
        assertThat(row(id).get("token_ciphertext")).isNotNull();
    }

    @Test
    @DisplayName("보내기 직전 확인: 가져간 뒤 보관 상한(수령 + 50분)이 지나면 임대가 남아도 보내지 않고, 다음 실행의 정리가 암호문을 지운다")
    void retentionExpiredBeforeSendSkipsRequest() {
        long id = pending(
                1501,
                SocialProvider.NAVER,
                "exp-sub",
                T0.minus(Duration.ofMinutes(49).plusSeconds(30)));
        ProviderRevocationOutboxMapper interfering = interferingBeforeSend(() -> clock.advance(Duration.ofSeconds(30)));

        assertThat(newWorker(interfering).processDue(5)).isEqualTo(1);

        assertThat(server.requests()).isEmpty();
        assertThat(row(id)).containsEntry("status", "IN_FLIGHT");
        assertThat(worker.processDue(5)).isZero();
        assertThat(row(id))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("token_ciphertext", null);
        assertThat(server.requests()).isEmpty();
    }

    /** 가져가기 뒤 재가입 확인 시점(보내기 직전 확인 바로 앞)에 {@code interference}를 실행하는 매퍼 대역. 나머지는 실제 매퍼에 위임한다. */
    private ProviderRevocationOutboxMapper interferingBeforeSend(Runnable interference) {
        ProviderRevocationOutboxMapper interfering = mock(ProviderRevocationOutboxMapper.class, delegatesTo(mapper));
        doAnswer(invocation -> {
                    interference.run();
                    return mapper.hasOtherActiveLink(
                            invocation.<String>getArgument(0),
                            invocation.<String>getArgument(1),
                            invocation.<Long>getArgument(2));
                })
                .when(interfering)
                .hasOtherActiveLink(anyString(), anyString(), anyLong());
        return interfering;
    }

    private ProviderRevocationWorker newWorker() {
        return newWorker(mapper);
    }

    private ProviderRevocationWorker newWorker(ProviderRevocationOutboxMapper outboxMapper) {
        return new ProviderRevocationWorker(
                outboxMapper,
                tx,
                clock,
                cipher,
                server.client(new OAuthProperties.Client(true, NAVER_ID, NAVER_SECRET)),
                LEASE);
    }

    /** 새 token을 만들어 암호화한 뒤 탈퇴 트랜잭션처럼 기록한다. token은 {@link #secrets}에 순서대로 남는다. */
    private long pending(long memberId, SocialProvider provider, String subject, Instant issuedAt) {
        String token = token();
        String ciphertext = cipher.encrypt(provider, memberId, token);
        tx.executeWithoutResult(
                status -> outbox.recordPending(memberId, provider, PREFIX + subject, ciphertext, issuedAt));
        secrets.add(ciphertext);
        return id(memberId, provider);
    }

    private long record(long memberId, SocialProvider provider, String subject, String ciphertext) {
        tx.executeWithoutResult(status -> outbox.recordPending(memberId, provider, PREFIX + subject, ciphertext, T0));
        secrets.add(ciphertext);
        return id(memberId, provider);
    }

    private String token() {
        String token = "fake-access-token-" + UUID.randomUUID();
        secrets.add(token);
        return token;
    }

    /** {@code n}번째로 만든 평문 token. */
    private String secret(int n) {
        return secrets.stream()
                .filter(s -> s.startsWith("fake-access-token-"))
                .skip(n)
                .findFirst()
                .orElseThrow();
    }

    /** 가져가기만 하고 결과를 쓰지 않은 채 죽은 작업자를 흉내 낸다. */
    private byte[] claimLikeCrashedWorker(long id) {
        byte[] owner = random(16);
        tx.executeWithoutResult(status -> {
            LocalDateTime now = kst(clock.instant());
            Due due = mapper.lockNextDue(now, now.minus(ProviderRevocationWorker.TOKEN_RETENTION), 6)
                    .orElseThrow();
            assertThat(due.id()).isEqualTo(id);
            mapper.claim(id, owner, now.plus(LEASE), now);
        });
        return owner;
    }

    private int finishAs(long id, byte[] owner) {
        return tx.execute(status -> mapper.finish(
                id, owner, ProviderRevocationOutboxMapper.Status.DONE, null, false, null, kst(clock.instant())));
    }

    private long activeMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = PREFIX + suffix + "@example.com";
        LocalDateTime now = kst(clock.instant());
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', 0, ?, ?)",
                email,
                "rv" + suffix,
                now,
                now);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
    }

    /** 다른 활성 회원이 같은 제공자 계정으로 가입했다. */
    private void rejoin(SocialProvider provider, String subject) {
        link(activeMember(), provider, subject, null);
    }

    /** 해제된(탈퇴) 연결. outbox의 회원 id에는 회원 행이 없으므로 별도 회원에 붙인다. 해제된 연결은 대조 대상이 아니다. */
    private void unlinked(SocialProvider provider, String subject) {
        link(activeMember(), provider, subject, kst(clock.instant()));
    }

    private void link(long memberId, SocialProvider provider, String subject, LocalDateTime unlinkedAt) {
        LocalDateTime now = kst(clock.instant());
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, unlinked_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                memberId,
                provider.name(),
                PREFIX + subject,
                unlinkedAt,
                now,
                now);
    }

    private long id(long memberId, SocialProvider provider) {
        return jdbc.queryForObject(
                "SELECT id FROM provider_revocation_outbox WHERE member_id = ? AND provider = ?",
                Long.class,
                memberId,
                provider.name());
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT * FROM provider_revocation_outbox WHERE id = ?", id);
    }

    private void assertNoSecrets(CapturedOutput output, String... subjects) {
        assertThat(output).doesNotContain(NAVER_SECRET, NAVER_ID);
        for (String secret : secrets) {
            assertThat(output).doesNotContain(secret);
        }
        for (String subject : subjects) {
            assertThat(output).doesNotContain(PREFIX + subject);
        }
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM provider_revocation_outbox");
        jdbc.update("DELETE FROM social_account WHERE subject LIKE ?", PREFIX + "%");
        jdbc.update("DELETE FROM member WHERE email LIKE ?", PREFIX + "%");
    }

    private static LocalDateTime kst(Instant instant) {
        return LocalDateTime.ofInstant(instant, ClockConfig.KST);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
