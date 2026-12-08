package com.agrihungry.auth.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Due;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Reason;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Status;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 폐기 outbox 매퍼와 스키마 제약을 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 10장). 끝나면 되돌린다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class ProviderRevocationOutboxMapperIntegrationTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 8, 10, 0, 0, 500_000_000);
    private static final LocalDateTime EXPIRED_AT = AT.minusMinutes(50);
    private static final LocalDateTime MICRO = AT.plusNanos(1_000);
    private static final String CT = "v1:AAAAAAAAAAAAAAAA:AAAAAAAAAAAAAAAAAAAAAAAA";
    private static final byte[] OWNER = new byte[16];
    private static final byte[] OTHER_OWNER = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

    @Autowired
    private ProviderRevocationOutboxMapper outbox;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM provider_revocation_outbox");
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        assertThat(Arrays.stream(ProviderRevocationOutboxMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isSynthetic() && Modifier.isAbstract(method.getModifiers())))
                .extracting(Method::getName)
                .isNotEmpty()
                .allSatisfy(name -> assertThat(sqlSessionFactory
                                .getConfiguration()
                                .hasStatement(ProviderRevocationOutboxMapper.class.getName() + "." + name))
                        .as(name)
                        .isTrue());
    }

    @Test
    @DisplayName("스키마: 상태·암호문·수령 시각·임대 조합 CHECK와 회원·제공자 유일성")
    void schemaConstraints() {
        insert(1, "GOOGLE", "PENDING", CT, 1, AT, AT, null, null);
        assertThatThrownBy(() -> insert(1, "GOOGLE", "NEEDS_REAUTH", null, null, null, null, null, null))
                .isInstanceOf(DuplicateKeyException.class);
        insert(1, "NAVER", "NEEDS_REAUTH", null, null, null, null, null, null);

        // 종결 상태에 암호문, 키 버전만, 호출 대기에 암호문·수령 시각 없음, NEEDS_REAUTH에 수령 시각, 일정·임대 짝, 알 수 없는 값.
        assertRejected(() -> insert(2, "GOOGLE", "DONE", CT, 1, AT, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "TERMINAL", CT, 1, AT, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "NEEDS_REAUTH", CT, 1, null, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "DONE", null, 1, AT, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "PENDING", null, null, AT, AT, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "PENDING", CT, 1, null, AT, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "NEEDS_REAUTH", null, null, AT, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "PENDING", CT, 1, AT, null, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "DONE", null, null, AT, AT, null, null));
        assertRejected(() -> insert(2, "GOOGLE", "IN_FLIGHT", CT, 1, AT, null, AT, null));
        assertRejected(() -> insert(2, "GOOGLE", "TERMINAL", null, null, AT, null, AT, OWNER));
        assertRejected(() -> insert(2, "GOOGLE", "UNKNOWN", null, null, AT, null, null, null));
        assertRejected(() -> insert(2, "KAKAO", "NEEDS_REAUTH", null, null, null, null, null, null));
        insert(2, "GOOGLE", "IN_FLIGHT", CT, 1, AT, null, AT, OWNER);
        insert(3, "GOOGLE", "HELD_REJOINED", CT, 1, AT, null, null, null);
        insert(4, "GOOGLE", "TERMINAL", null, null, AT, null, null, null);
    }

    @Test
    @DisplayName("기록: 없으면 넣고 있으면 어떤 열도 바꾸지 않는다. 결과 없음은 빈 Optional")
    void insertIfAbsentKeepsExisting() {
        assertThat(outbox.selectByMemberAndProvider(9, "GOOGLE")).isEmpty();
        outbox.insertIfAbsent(9, "GOOGLE", "sub", CT, 1, AT, Status.PENDING, AT, AT);
        Map<String, Object> first = row(9);

        outbox.insertIfAbsent(9, "GOOGLE", "other", null, null, null, Status.NEEDS_REAUTH, null, AT.plusHours(1));

        assertThat(row(9)).isEqualTo(first);
        assertThat(outbox.selectByMemberAndProvider(9, "GOOGLE")).hasValueSatisfying(stored -> {
            assertThat(stored.subject()).isEqualTo("sub");
            assertThat(stored.status()).isEqualTo("PENDING");
            assertThat(stored.tokenCiphertext()).isEqualTo(CT);
        });
    }

    @Test
    @DisplayName("가져가기: 처리 시각 같음 포함·지난 임대만(같은 시각 제외)·시도 상한 제외·보관 상한 경계 제외, id 순")
    void lockNextDueBoundaries() {
        insert(1, "GOOGLE", "PENDING", CT, 1, AT, MICRO, null, null); // 아직 아님
        insert(2, "GOOGLE", "IN_FLIGHT", CT, 1, AT, null, AT, OWNER); // 임대 끝 = 지금(아직 임대 중)
        insert(3, "GOOGLE", "PENDING", CT, 1, EXPIRED_AT, AT, null, null); // 보관 상한 = 지금
        insertWithAttempts(4, "PENDING", AT, AT, null, null, 6); // 시도 상한
        insert(5, "GOOGLE", "HELD_REJOINED", CT, 1, AT, null, null, null);
        insert(6, "GOOGLE", "NEEDS_REAUTH", null, null, null, null, null, null);
        assertThat(outbox.lockNextDue(AT, EXPIRED_AT, 6)).isEmpty();

        insert(7, "NAVER", "PENDING", CT, 1, EXPIRED_AT.plusNanos(1_000), AT, null, null);
        insert(8, "GOOGLE", "IN_FLIGHT", CT, 1, AT, null, AT.minusNanos(1_000), OWNER);
        Due first = outbox.lockNextDue(AT, EXPIRED_AT, 6).orElseThrow();
        assertThat(first.memberId()).isEqualTo(7);
        assertThat(first.provider()).isEqualTo("NAVER");
        assertThat(first.tokenCiphertext()).isEqualTo(CT);
        outbox.claim(first.id(), OTHER_OWNER, AT.plusMinutes(1), AT);
        assertThat(row(7))
                .containsEntry("status", "IN_FLIGHT")
                .containsEntry("attempts", 1)
                .containsEntry("lease_until", AT.plusMinutes(1))
                .containsEntry("next_attempt_at", null);
        assertThat(outbox.lockNextDue(AT, EXPIRED_AT, 6)).map(Due::memberId).contains(8L);
    }

    @Test
    @DisplayName("결과 기록: 같은 claim_token·IN_FLIGHT일 때만 1행. 암호문 유지/삭제와 다음 처리 시각")
    void finishRequiresOwner() {
        insert(1, "GOOGLE", "IN_FLIGHT", CT, 1, AT, null, AT, OWNER);
        long id = id(1);

        assertThat(outbox.finish(id, OTHER_OWNER, Status.DONE, null, false, null, AT))
                .isZero();
        assertThat(outbox.finish(id, OWNER, Status.PENDING, Reason.RETRYABLE, true, AT.plusMinutes(1), AT))
                .isOne();
        assertThat(row(1))
                .containsEntry("status", "PENDING")
                .containsEntry("token_ciphertext", CT)
                .containsEntry("key_version", 1)
                .containsEntry("claim_token", null)
                .containsEntry("next_attempt_at", AT.plusMinutes(1))
                .containsEntry("last_error", "RETRYABLE");
        assertThat(outbox.finish(id, OWNER, Status.DONE, null, false, null, AT)).isZero();

        outbox.claim(id, OTHER_OWNER, AT.plusMinutes(1), AT);
        assertThat(outbox.finish(id, OTHER_OWNER, Status.TERMINAL, Reason.CONFIG, false, null, AT))
                .isOne();
        assertThat(row(1))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "CONFIG")
                .containsEntry("token_ciphertext", null)
                .containsEntry("key_version", null);
    }

    @Test
    @DisplayName("보내기 직전 확인: 같은 claim_token·IN_FLIGHT·임대 남음(lease_until > now)·보관 상한 전(issued > expiredAt)일 때만 true")
    void stillOwnedBoundaries() {
        insert(1, "GOOGLE", "IN_FLIGHT", CT, 1, EXPIRED_AT.plusNanos(1_000), null, MICRO, OWNER);
        long id = id(1);

        assertThat(outbox.isStillOwned(id, OWNER, AT, EXPIRED_AT)).isTrue();
        assertThat(outbox.isStillOwned(id, OTHER_OWNER, AT, EXPIRED_AT)).isFalse();
        assertThat(outbox.isStillOwned(id, OWNER, MICRO, EXPIRED_AT)).isFalse();
        assertThat(outbox.isStillOwned(id, OWNER, AT, EXPIRED_AT.plusNanos(1_000)))
                .isFalse();
        assertThat(outbox.isStillOwned(id + 1, OWNER, AT, EXPIRED_AT)).isFalse();

        assertThat(outbox.finish(id, OWNER, Status.PENDING, Reason.RETRYABLE, true, AT, AT))
                .isOne();
        assertThat(outbox.isStillOwned(id, OWNER, AT, EXPIRED_AT)).isFalse();
    }

    @Test
    @DisplayName("정리: 수령 + 50분(같은 시각 포함) 지난 암호문만 지운다. 대기·임대는 TERMINAL, HELD_REJOINED는 상태·분류 유지. 시도 상한의 끝난 임대도 닫는다")
    void expireAndExhaust() {
        insert(1, "GOOGLE", "PENDING", CT, 1, EXPIRED_AT, AT, null, null);
        insert(2, "GOOGLE", "IN_FLIGHT", CT, 1, EXPIRED_AT, null, AT.plusMinutes(1), OWNER);
        insertHeld(3, EXPIRED_AT);
        insert(4, "GOOGLE", "PENDING", CT, 1, EXPIRED_AT.plusNanos(1_000), AT, null, null);
        insert(5, "GOOGLE", "TERMINAL", null, null, EXPIRED_AT.minusHours(1), null, null, null);

        assertThat(outbox.lockExpired(EXPIRED_AT, 2)).containsExactly(id(1), id(2));
        assertThat(outbox.expire(List.of(), AT)).isZero();
        assertThat(outbox.expire(outbox.lockExpired(EXPIRED_AT, 100), AT)).isEqualTo(3);

        assertThat(row(1))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("next_attempt_at", null);
        assertThat(row(2))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "EXPIRED_UNCONFIRMED")
                .containsEntry("claim_token", null)
                .containsEntry("lease_until", null);
        assertThat(row(3))
                .containsEntry("status", "HELD_REJOINED")
                .containsEntry("last_error", "REJOINED")
                .containsEntry("token_ciphertext", null);
        assertThat(row(4)).containsEntry("status", "PENDING").containsEntry("token_ciphertext", CT);
        assertThat(outbox.lockExpired(EXPIRED_AT, 100)).isEmpty();

        insertWithAttempts(6, "IN_FLIGHT", AT, null, AT.minusNanos(1_000), OWNER, 6);
        insertWithAttempts(7, "IN_FLIGHT", AT, null, AT, OWNER, 6);
        insertWithAttempts(8, "IN_FLIGHT", AT, null, AT.minusNanos(1_000), OWNER, 5);
        assertThat(outbox.lockAbandoned(AT, 6, 100)).containsExactly(id(6));
        assertThat(outbox.exhaustAbandoned(List.of(), AT)).isZero();
        assertThat(outbox.exhaustAbandoned(outbox.lockAbandoned(AT, 6, 100), AT))
                .isOne();
        assertThat(row(6))
                .containsEntry("status", "TERMINAL")
                .containsEntry("last_error", "RETRIES_EXHAUSTED")
                .containsEntry("token_ciphertext", null);
        assertThat(row(7)).containsEntry("status", "IN_FLIGHT");
        assertThat(row(8)).containsEntry("status", "IN_FLIGHT");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("정리 SKIP LOCKED: 다른 트랜잭션이 잡은 만료·시도 상한 행과 만료 전 행을 기다리지 않고 건너뛰며 상태를 바꾸지 않는다. 풀린 뒤 다음 정리에서 처리")
    void sweepSkipsLockedRows() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        try {
            insert(1, "GOOGLE", "PENDING", CT, 1, EXPIRED_AT, AT, null, null); // 만료, 잡힘
            insert(2, "GOOGLE", "PENDING", CT, 1, EXPIRED_AT, AT, null, null); // 만료, 자유
            insert(3, "GOOGLE", "PENDING", CT, 1, AT, AT, null, null); // 만료 전, 잡힘(바로 처리 가능한 행)
            insertWithAttempts(4, "IN_FLIGHT", AT, null, AT.minusNanos(1_000), OWNER, 6); // 시도 상한, 잡힘
            insertWithAttempts(5, "IN_FLIGHT", AT, null, AT.minusNanos(1_000), OWNER, 6); // 시도 상한, 자유
            Map<String, Object> lockedUnexpired = row(3);

            tx.executeWithoutResult(holder -> {
                for (long member : new long[] {1, 3, 4}) {
                    jdbc.queryForList("SELECT id FROM provider_revocation_outbox WHERE id = ? FOR UPDATE", id(member));
                }
                otherTransaction(tx, () -> {
                    List<Long> expired = outbox.lockExpired(EXPIRED_AT, 100);
                    assertThat(expired).containsExactly(id(2));
                    assertThat(outbox.expire(expired, AT)).isOne();
                    List<Long> abandoned = outbox.lockAbandoned(AT, 6, 100);
                    assertThat(abandoned).containsExactly(id(5));
                    assertThat(outbox.exhaustAbandoned(abandoned, AT)).isOne();
                });
            });

            assertThat(row(1)).containsEntry("status", "PENDING").containsEntry("token_ciphertext", CT);
            assertThat(row(2)).containsEntry("status", "TERMINAL").containsEntry("token_ciphertext", null);
            assertThat(row(3)).isEqualTo(lockedUnexpired);
            assertThat(row(4)).containsEntry("status", "IN_FLIGHT").containsEntry("token_ciphertext", CT);
            assertThat(row(5)).containsEntry("last_error", "RETRIES_EXHAUSTED");

            tx.executeWithoutResult(next -> {
                assertThat(outbox.expire(outbox.lockExpired(EXPIRED_AT, 100), AT))
                        .isOne();
                assertThat(outbox.exhaustAbandoned(outbox.lockAbandoned(AT, 6, 100), AT))
                        .isOne();
            });
            assertThat(row(1)).containsEntry("status", "TERMINAL").containsEntry("token_ciphertext", null);
            assertThat(row(3)).isEqualTo(lockedUnexpired);
            assertThat(row(4)).containsEntry("status", "TERMINAL").containsEntry("last_error", "RETRIES_EXHAUSTED");
        } finally {
            clean();
        }
    }

    /** 다른 커넥션의 트랜잭션에서 실행한다. 잠금을 기다리게 되면 제한 시간 안에 끝나지 않아 실패한다. */
    private static void otherTransaction(TransactionTemplate tx, Runnable work) {
        CompletableFuture.runAsync(() -> tx.executeWithoutResult(inner -> work.run()))
                .orTimeout(20, TimeUnit.SECONDS)
                .join();
    }

    @Test
    @DisplayName("재가입 확인: 같은 제공자·바이트 같은 subject의 다른 회원 활성 연결만. 끝 공백·대소문자·다른 제공자·해제·자기 자신은 아님")
    void otherActiveLink() {
        long withdrawn = member("rvm-gone", "WITHDRAWN", AT);
        long rejoined = member("rvm-back", "ACTIVE", null);
        link(withdrawn, "GOOGLE", "sub-A", AT);
        link(withdrawn, "GOOGLE", "sub-own", null);
        link(rejoined, "GOOGLE", "sub-B ", null);
        link(rejoined, "GOOGLE", "sub-c", null);
        link(rejoined, "NAVER", "sub-D", null);
        link(rejoined, "GOOGLE", "sub-E", AT);

        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-A", withdrawn)).isFalse();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-own", withdrawn)).isFalse();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-B", withdrawn)).isFalse();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-C", withdrawn)).isFalse();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-D", withdrawn)).isFalse();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-E", withdrawn)).isFalse();

        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-B ", withdrawn)).isTrue();
        assertThat(outbox.hasOtherActiveLink("GOOGLE", "sub-c", withdrawn)).isTrue();
        assertThat(outbox.hasOtherActiveLink("NAVER", "sub-D", withdrawn)).isTrue();
    }

    /** CHECK 위반은 드라이버 SQLState에 따라 번역 타입이 달라(11.12) 타입 대신 제약 이름으로 본다. */
    private void assertRejected(Runnable insert) {
        assertThatThrownBy(insert::run)
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_provider_revocation_outbox_");
    }

    private void insert(
            long memberId,
            String provider,
            String status,
            String ciphertext,
            Integer keyVersion,
            LocalDateTime issuedAt,
            LocalDateTime nextAttemptAt,
            LocalDateTime leaseUntil,
            byte[] owner) {
        jdbc.update(
                "INSERT INTO provider_revocation_outbox (member_id, provider, subject, token_ciphertext, key_version,"
                        + " token_issued_at, status, attempts, next_attempt_at, lease_until, claim_token, created_at,"
                        + " updated_at) VALUES (?, ?, 'sub', ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                memberId,
                provider,
                ciphertext,
                keyVersion,
                issuedAt,
                status,
                nextAttemptAt,
                leaseUntil,
                owner,
                AT,
                AT);
    }

    private void insertWithAttempts(
            long memberId,
            String status,
            LocalDateTime issuedAt,
            LocalDateTime nextAttemptAt,
            LocalDateTime leaseUntil,
            byte[] owner,
            int attempts) {
        insert(memberId, "GOOGLE", status, CT, 1, issuedAt, nextAttemptAt, leaseUntil, owner);
        jdbc.update("UPDATE provider_revocation_outbox SET attempts = ? WHERE member_id = ?", attempts, memberId);
    }

    private void insertHeld(long memberId, LocalDateTime issuedAt) {
        insert(memberId, "GOOGLE", "HELD_REJOINED", CT, 1, issuedAt, null, null, null);
        jdbc.update("UPDATE provider_revocation_outbox SET last_error = 'REJOINED' WHERE member_id = ?", memberId);
    }

    private long member(String nickname, String status, LocalDateTime withdrawnAt) {
        String email = nickname + "@example.com";
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, withdrawn_at, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', ?, 0, ?, ?, ?)",
                email,
                nickname,
                status,
                withdrawnAt,
                AT,
                AT);
        return jdbc.queryForObject("SELECT id FROM member WHERE email = ?", Long.class, email);
    }

    private void link(long memberId, String provider, String subject, LocalDateTime unlinkedAt) {
        jdbc.update(
                "INSERT INTO social_account (member_id, provider, subject, unlinked_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                memberId,
                provider,
                subject,
                unlinkedAt,
                AT,
                AT);
    }

    private long id(long memberId) {
        return jdbc.queryForObject(
                "SELECT id FROM provider_revocation_outbox WHERE member_id = ?", Long.class, memberId);
    }

    private Map<String, Object> row(long memberId) {
        return jdbc.queryForMap("SELECT * FROM provider_revocation_outbox WHERE member_id = ?", memberId);
    }
}
