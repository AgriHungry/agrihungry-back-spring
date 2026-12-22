package com.agrihungry.global.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Docker 없이 재시도 경계(새 트랜잭션·횟수 제한·재시도 대상 판별)를 확인한다. */
class DeadlockRetryTransactionTest {

    private final RecordingTransactionManager tm = new RecordingTransactionManager();
    private final List<Integer> pauses = new ArrayList<>();
    private final DeadlockRetryTransaction retry = new DeadlockRetryTransaction(tm, 3, pauses::add);

    @AfterEach
    void clearSync() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        Thread.interrupted();
    }

    static PessimisticLockingFailureException deadlock() {
        return new PessimisticLockingFailureException(
                "Deadlock found", new SQLException("Deadlock found when trying to get lock", "40001", 1213));
    }

    static CannotAcquireLockException lockWaitTimeout() {
        return new CannotAcquireLockException(
                "Lock wait timeout", new SQLException("Lock wait timeout exceeded", "40001", 1205));
    }

    @Test
    @DisplayName("교착 한 번 뒤에는 새 트랜잭션에서 다시 실행하고 두 번째 시도의 결과만 돌려준다")
    void deadlockOnce_retriesInFreshTransaction() {
        AtomicInteger calls = new AtomicInteger();

        String result = retry.execute("op", () -> {
            if (calls.incrementAndGet() == 1) {
                throw deadlock();
            }
            return "second";
        });

        assertThat(result).isEqualTo("second");
        assertThat(calls).hasValue(2);
        assertThat(tm.events).containsExactly("begin", "rollback", "begin", "commit");
        assertThat(tm.distinctStatuses()).isEqualTo(2);
        assertThat(pauses).containsExactly(1);
    }

    @Test
    @DisplayName("계속 교착이면 최대 3회 뒤 원래 교착 예외를 던지고 커밋은 한 번도 없다")
    void deadlockEveryTime_exhaustsAndRethrowsWithoutCommit() {
        AtomicInteger calls = new AtomicInteger();
        PessimisticLockingFailureException last = deadlock();

        assertThatThrownBy(() -> retry.execute("op", () -> {
                    calls.incrementAndGet();
                    throw last;
                }))
                .isSameAs(last);

        assertThat(calls).hasValue(3);
        assertThat(tm.events).containsExactly("begin", "rollback", "begin", "rollback", "begin", "rollback");
        assertThat(pauses).containsExactly(1, 2);
    }

    @Test
    @DisplayName("잠금 대기 초과(1205)·SQL 원인 없는 잠금 실패·비즈니스 예외는 재시도하지 않는다")
    void nonDeadlockFailures_notRetried() {
        for (RuntimeException failure : List.of(
                lockWaitTimeout(),
                new PessimisticLockingFailureException("no sql cause"),
                new IllegalStateException("business"))) {
            tm.events.clear();
            AtomicInteger calls = new AtomicInteger();
            assertThatThrownBy(() -> retry.execute("op", () -> {
                        calls.incrementAndGet();
                        throw failure;
                    }))
                    .isSameAs(failure);
            assertThat(calls).as(failure.getMessage()).hasValue(1);
            assertThat(tm.events).containsExactly("begin", "rollback");
        }
        assertThat(pauses).isEmpty();
    }

    @Test
    @DisplayName("원인 사슬 어디든 MySQL 1213이면 교착이다. 40001만으로는 아니다(Connector/J가 1205도 40001로 보고)")
    void isDeadlock_detectsVendorCode1213InCauseChainOnly() {
        assertThat(DeadlockRetryTransaction.isDeadlock(new RuntimeException(new PessimisticLockingFailureException(
                        "x", new SQLException("Deadlock found", "40001", 1213)))))
                .isTrue();
        assertThat(DeadlockRetryTransaction.isDeadlock(new SQLException("x", null, 1213)))
                .isTrue();
        assertThat(DeadlockRetryTransaction.isDeadlock(new SQLException("x", "40001")))
                .isFalse();
        assertThat(DeadlockRetryTransaction.isDeadlock(lockWaitTimeout())).isFalse();
        assertThat(DeadlockRetryTransaction.isDeadlock(new RuntimeException("x")))
                .isFalse();
    }

    @Test
    @DisplayName("커밋에서 난 예외는 결과를 알 수 없으므로 교착 분류여도 재시도하지 않는다")
    void commitFailure_notRetried() {
        tm.failCommitWith = deadlock();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> retry.execute("op", () -> calls.incrementAndGet()))
                .isSameAs(tm.failCommitWith);

        assertThat(calls).hasValue(1);
        assertThat(tm.events).containsExactly("begin", "commit");
        assertThat(pauses).isEmpty();
    }

    @Test
    @DisplayName("롤백이 실패하면 그 예외를 던지고 재시도하지 않는다")
    void rollbackFailure_notRetried() {
        tm.failRollback = true;
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> retry.execute("op", () -> {
                    calls.incrementAndGet();
                    throw deadlock();
                }))
                .isInstanceOf(TransactionSystemException.class);

        assertThat(calls).hasValue(1);
        assertThat(pauses).isEmpty();
    }

    @Test
    @DisplayName("바깥 트랜잭션이 있으면 참여해 한 번만 실행하고 교착을 그대로 전파한다")
    void outerTransaction_noRetry() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        AtomicInteger calls = new AtomicInteger();
        PessimisticLockingFailureException failure = deadlock();

        assertThatThrownBy(() -> retry.execute("op", () -> {
                    calls.incrementAndGet();
                    throw failure;
                }))
                .isSameAs(failure);

        assertThat(calls).hasValue(1);
        assertThat(pauses).isEmpty();
    }

    @Test
    @DisplayName("대기 중 인터럽트되면 다시 실행하지 않고 원래 교착을 던지며 인터럽트 표시를 남긴다")
    void interruptedDuringBackoff_stops() {
        DeadlockRetryTransaction interrupting = new DeadlockRetryTransaction(tm, 3, attempt -> {
            throw new InterruptedException();
        });
        AtomicInteger calls = new AtomicInteger();
        PessimisticLockingFailureException failure = deadlock();

        assertThatThrownBy(() -> interrupting.execute("op", () -> {
                    calls.incrementAndGet();
                    throw failure;
                }))
                .isSameAs(failure);

        assertThat(calls).hasValue(1);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    @DisplayName("시도 횟수는 1 이상이어야 한다")
    void maxAttempts_mustBePositive() {
        assertThatThrownBy(() -> new DeadlockRetryTransaction(tm, 0, attempt -> {}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 시작·커밋·롤백 순서와 상태 객체를 기록한다. */
    static final class RecordingTransactionManager implements PlatformTransactionManager {

        final List<String> events = new ArrayList<>();
        final List<TransactionStatus> statuses = new ArrayList<>();
        RuntimeException failCommitWith;
        boolean failRollback;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            events.add("begin");
            SimpleTransactionStatus status = new SimpleTransactionStatus(true);
            statuses.add(status);
            return status;
        }

        @Override
        public void commit(TransactionStatus status) {
            events.add("commit");
            if (failCommitWith != null) {
                throw failCommitWith;
            }
        }

        @Override
        public void rollback(TransactionStatus status) {
            events.add("rollback");
            if (failRollback) {
                throw new TransactionSystemException("rollback failed");
            }
        }

        long distinctStatuses() {
            return statuses.stream().distinct().count();
        }
    }
}
