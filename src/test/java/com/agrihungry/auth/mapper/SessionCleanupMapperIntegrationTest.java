package com.agrihungry.auth.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.SessionCleanupMapper.Entry;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 세션 정리 대기열 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 잠금 절만 커밋하고 직접 지운다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class SessionCleanupMapperIntegrationTest {

    private static final long UNKNOWN = 999_999;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);

    @Autowired
    private SessionCleanupMapper queue;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM auth_session_cleanup");
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        assertThat(Arrays.stream(SessionCleanupMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isSynthetic() && Modifier.isAbstract(method.getModifiers())))
                .extracting(Method::getName)
                .isNotEmpty()
                .allSatisfy(name -> assertThat(sqlSessionFactory
                                .getConfiguration()
                                .hasStatement(SessionCleanupMapper.class.getName() + "." + name))
                        .as(name)
                        .isTrue());
    }

    @Test
    @DisplayName("결과 없음: Optional은 빈 값, 없는 회원은 비활성")
    void noResult() {
        assertThat(queue.lockDue(UNKNOWN, AT)).isEmpty();
        assertThat(queue.lockNextDue(AT)).isEmpty();
        assertThat(queue.isActiveMember(UNKNOWN)).isFalse();
    }

    @Test
    @DisplayName("대기열: 회원당 한 행·더 이른 시각 유지, 처리 시각 경계와 순서, 임대·실패 기록(255자 절단)·해제(NULL 오류)·삭제")
    void queueLifecycle() {
        queue.enqueue(1, AT);
        queue.enqueue(1, AT.plusHours(1));
        assertThat(dueAt(1)).isEqualTo(AT);
        queue.enqueue(1, AT.minusHours(1));
        assertThat(dueAt(1)).isEqualTo(AT.minusHours(1));
        queue.enqueue(3, AT.minusHours(2));
        queue.enqueue(2, AT.minusHours(2));
        queue.enqueue(4, AT.plusNanos(1_000));

        assertThat(queue.lockDue(4, AT)).isEmpty();
        assertThat(queue.lockDue(4, AT.plusNanos(1_000))).isPresent();
        Entry first = queue.lockNextDue(AT).orElseThrow();
        assertThat(first).isEqualTo(new Entry(first.id(), 3, 0));
        queue.claim(first.id(), AT.plusMinutes(1));
        assertThat(queue.lockNextDue(AT)).map(Entry::memberId).contains(2L);
        assertThat(queue.lockDue(3, AT)).isEmpty();
        assertThat(queue.lockDue(3, AT.plusMinutes(1))).contains(new Entry(first.id(), 3, 1));

        assertThat(lastError(3)).isNull();
        queue.recordFailure(first.id(), "e".repeat(300), AT.plusHours(3));
        assertThat(lastError(3)).isEqualTo("e".repeat(255));
        assertThat(dueAt(3)).isEqualTo(AT.plusHours(3));
        queue.release(first.id(), AT);
        assertThat(lastError(3)).isNull();
        assertThat(queue.lockDue(3, AT)).contains(new Entry(first.id(), 3, 0));
        queue.delete(first.id());
        assertThat(queue.lockDue(3, AT.plusDays(1))).isEmpty();
    }

    @Test
    @DisplayName("활성 확인: ACTIVE만 true")
    void activeMember() {
        long active = member("s-active", "ACTIVE", null);
        long withdrawn = member("s-gone", "WITHDRAWN", AT);

        assertThat(queue.isActiveMember(active)).isTrue();
        assertThat(queue.isActiveMember(withdrawn)).isFalse();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("잠금 절: FOR UPDATE SKIP LOCKED는 다른 트랜잭션이 잡은 행을 기다리지 않고 건너뛴다")
    void skipsLockedRows() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        try {
            queue.enqueue(1, AT.minusSeconds(2));
            queue.enqueue(2, AT.minusSeconds(1));
            tx.executeWithoutResult(status -> {
                assertThat(queue.lockNextDue(AT)).map(Entry::memberId).contains(1L);
                otherTransaction(tx, () -> {
                    assertThat(queue.lockDue(1, AT)).isEmpty();
                    assertThat(queue.lockNextDue(AT)).map(Entry::memberId).contains(2L);
                });
            });
            tx.executeWithoutResult(status -> {
                assertThat(queue.lockDue(2, AT)).isPresent();
                otherTransaction(
                        tx,
                        () -> assertThat(queue.lockNextDue(AT))
                                .map(Entry::memberId)
                                .contains(1L));
            });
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

    private LocalDateTime dueAt(long memberId) {
        return jdbc.queryForObject(
                "SELECT next_attempt_at FROM auth_session_cleanup WHERE member_id = ?", LocalDateTime.class, memberId);
    }

    private String lastError(long memberId) {
        return jdbc.queryForObject(
                "SELECT last_error FROM auth_session_cleanup WHERE member_id = ?", String.class, memberId);
    }
}
