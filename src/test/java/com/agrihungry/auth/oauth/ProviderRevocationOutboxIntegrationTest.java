package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Due;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Stored;
import com.agrihungry.auth.oauth.ProviderRevocationOutbox.RecordResult;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.member.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * outbox 기록({@link ProviderRevocationOutbox})을 실제 MySQL로 본다: 호출자 트랜잭션 필수·원자적 롤백, 회원·제공자당 한 행과 기존 행 보존. 3단계의 탈퇴 연결 전이라
 * 회원 탈퇴 대신 같은 트랜잭션의 회원 상태 갱신으로 흉내 낸다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class ProviderRevocationOutboxIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-12-08T01:00:00.123456789Z");
    private static final String SUFFIX = UUID.randomUUID().toString().substring(0, 8);
    private static final String EMAIL = "rvo-" + SUFFIX + "@example.com";

    @Autowired
    private ProviderRevocationOutbox outbox;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MutableClock clock;

    private final ProviderTokenCipher cipher = new ProviderTokenCipher(Map.of(7, random(32)), 7, random(40));
    private long memberId;

    @BeforeEach
    void setUp() {
        clock.setTo(T0);
        deleteRows();
        LocalDateTime now = kst(T0);
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', 0, ?, ?)",
                EMAIL,
                "rvo" + SUFFIX,
                now,
                now);
        memberId = jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, EMAIL);
    }

    @AfterEach
    void tearDown() {
        clock.reset();
        deleteRows();
    }

    @Test
    @DisplayName("트랜잭션 밖에서 부르면 IllegalTransactionStateException, 행 없음")
    void requiresCallerTransaction() {
        String ciphertext = encrypt(SocialProvider.GOOGLE);

        assertThatThrownBy(() -> outbox.recordPending(memberId, SocialProvider.GOOGLE, "sub", ciphertext, T0))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> outbox.recordNeedsReauth(memberId, SocialProvider.NAVER, "sub"))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(rows()).isZero();
    }

    @Test
    @DisplayName("원자성: 호출자 트랜잭션이 롤백되면 outbox 행 0개·회원 ACTIVE, 커밋하면 PENDING·NEEDS_REAUTH 행이 함께 남는다")
    void recordFollowsCallerTransaction() {
        String ciphertext = encrypt(SocialProvider.GOOGLE);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    withdrawMember();
                    outbox.recordPending(memberId, SocialProvider.GOOGLE, "g-sub", ciphertext, T0);
                    outbox.recordNeedsReauth(memberId, SocialProvider.NAVER, "n-sub");
                    throw new IllegalStateException("simulated withdrawal failure");
                }))
                .hasMessage("simulated withdrawal failure");
        assertThat(rows()).isZero();
        assertThat(memberStatus()).isEqualTo("ACTIVE");

        tx.executeWithoutResult(status -> {
            withdrawMember();
            assertThat(outbox.recordPending(memberId, SocialProvider.GOOGLE, "g-sub", ciphertext, T0))
                    .isEqualTo(RecordResult.RECORDED);
            assertThat(outbox.recordNeedsReauth(memberId, SocialProvider.NAVER, "n-sub"))
                    .isEqualTo(RecordResult.RECORDED);
        });

        assertThat(memberStatus()).isEqualTo("WITHDRAWN");
        Map<String, Object> pending = row(SocialProvider.GOOGLE);
        assertThat(pending)
                .containsEntry("status", "PENDING")
                .containsEntry("subject", "g-sub")
                .containsEntry("token_ciphertext", ciphertext)
                .containsEntry("key_version", 7)
                .containsEntry("token_issued_at", kst(T0).withNano(123_456_000))
                .containsEntry("next_attempt_at", kst(T0).withNano(123_456_000))
                .containsEntry("attempts", 0)
                .containsEntry("claim_token", null)
                .containsEntry("lease_until", null)
                .containsEntry("last_error", null);
        assertThat(row(SocialProvider.NAVER))
                .containsEntry("status", "NEEDS_REAUTH")
                .containsEntry("token_ciphertext", null)
                .containsEntry("key_version", null)
                .containsEntry("token_issued_at", null)
                .containsEntry("next_attempt_at", null)
                .containsEntry("attempts", 0);
    }

    @Test
    @DisplayName(
            "멱등: 같은 값은 RECORDED, 새 암호문·NEEDS_REAUTH는 ALREADY_RECORDED, 다른 subject는 SUBJECT_MISMATCH. 기존 행은 바뀌지 않는다")
    void existingRowKept() {
        String first = encrypt(SocialProvider.GOOGLE);
        String second = encrypt(SocialProvider.GOOGLE);

        assertThat(record(first, "sub", T0)).isEqualTo(RecordResult.RECORDED);
        assertThat(record(first, "sub", T0)).isEqualTo(RecordResult.RECORDED);
        Map<String, Object> before = row(SocialProvider.GOOGLE);

        clock.setTo(T0.plusSeconds(600));
        assertThat(record(second, "sub", T0.plusSeconds(300))).isEqualTo(RecordResult.ALREADY_RECORDED);
        RecordResult needsReauth =
                tx.execute(status -> outbox.recordNeedsReauth(memberId, SocialProvider.GOOGLE, "sub"));
        assertThat(needsReauth).isEqualTo(RecordResult.ALREADY_RECORDED);
        assertThat(record(second, "other-sub", T0)).isEqualTo(RecordResult.SUBJECT_MISMATCH);
        assertThat(record(second, "sub ", T0)).isEqualTo(RecordResult.SUBJECT_MISMATCH);

        assertThat(rows()).isOne();
        assertThat(row(SocialProvider.GOOGLE)).isEqualTo(before);
    }

    @Test
    @DisplayName("입력 검증: 봉투가 아닌 암호문·빈 subject·회원 id 0은 값 없는 IllegalArgumentException, 행 없음")
    void rejectsInvalidInput() {
        String raw = "fake-access-token-" + UUID.randomUUID();

        assertThatThrownBy(() -> record(raw, "sub", T0))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain(raw);
        assertThatThrownBy(() -> record(null, "sub", T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> record(encrypt(SocialProvider.GOOGLE), "", T0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        tx.executeWithoutResult(status -> outbox.recordNeedsReauth(0, SocialProvider.GOOGLE, "sub")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rows()).isZero();
    }

    @Test
    @DisplayName("미래 수령 시각(지금 + 1µs·1초)은 거부하고 행 없음, 지금과 같은 시각은 허용")
    void rejectsFutureIssuedAt() {
        String ciphertext = encrypt(SocialProvider.GOOGLE);

        assertThatThrownBy(() -> record(ciphertext, "sub", T0.plusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("token issued time must not be in the future");
        assertThatThrownBy(() -> record(ciphertext, "sub", T0.plusNanos(1_000)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rows()).isZero();

        RecordResult now = record(ciphertext, "sub", T0);
        assertThat(now).isEqualTo(RecordResult.RECORDED);
    }

    @Test
    @DisplayName("행 record의 toString에 암호문·subject가 없다")
    void rowsRedacted() {
        String ciphertext = encrypt(SocialProvider.GOOGLE);

        assertThat(new Stored(1, "secret-subject", "PENDING", ciphertext).toString())
                .doesNotContain(ciphertext, "secret-subject");
        assertThat(new Due(1, 2, "GOOGLE", "secret-subject", ciphertext, 0).toString())
                .doesNotContain(ciphertext, "secret-subject");
    }

    private RecordResult record(String ciphertext, String subject, Instant issuedAt) {
        return tx.execute(
                status -> outbox.recordPending(memberId, SocialProvider.GOOGLE, subject, ciphertext, issuedAt));
    }

    private String encrypt(SocialProvider provider) {
        return cipher.encrypt(provider, memberId, "fake-access-token-" + UUID.randomUUID());
    }

    private void withdrawMember() {
        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = updated_at WHERE id = ?", memberId);
    }

    private String memberStatus() {
        return jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, memberId);
    }

    private int rows() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM provider_revocation_outbox WHERE member_id = ?", Integer.class, memberId);
    }

    private Map<String, Object> row(SocialProvider provider) {
        return jdbc.queryForMap(
                "SELECT * FROM provider_revocation_outbox WHERE member_id = ? AND provider = ?",
                memberId,
                provider.name());
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM provider_revocation_outbox");
        jdbc.update("DELETE FROM member WHERE email = ?", EMAIL);
    }

    private static LocalDateTime kst(Instant instant) {
        return LocalDateTime.ofInstant(instant, ClockConfig.KST);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }
}
