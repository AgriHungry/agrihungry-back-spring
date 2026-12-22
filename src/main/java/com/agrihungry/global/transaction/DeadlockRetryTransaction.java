package com.agrihungry.global.transaction;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 작업을 새 쓰기 트랜잭션에서 실행하고, InnoDB 교착 희생(MySQL 오류 1213)일 때만 <b>새 트랜잭션으로</b> 처음부터 다시 실행한다.
 *
 * <ul>
 *   <li>InnoDB는 교착 희생 트랜잭션 전체를 롤백한다. 재시도는 이전 시도의 쓰기가 하나도 남지 않은 상태에서 현재 커밋된 상태를 다시 읽고 판단하므로, 롤백된 시도의 결과를
 *       응답으로 돌려주지 않는다.
 *   <li>잠금 대기 초과(1205)·NOWAIT(3572)·비즈니스 예외·커밋/롤백 실패는 재시도하지 않고 그대로 던진다. 커밋 실패는 결과를 알 수 없어서 다시 실행하면 안 된다.
 *   <li>최대 {@value #MAX_ATTEMPTS}회. 모두 교착이면 마지막 예외를 던진다(전역 처리기의 500). 이때 커밋된 쓰기는 없다.
 *   <li>이미 바깥 트랜잭션이 있으면 그 트랜잭션에 참여해 한 번만 실행한다. 바깥 트랜잭션은 롤백 전용이 되었으므로 안에서 재시도하면 안 된다.
 * </ul>
 */
@Slf4j
@Component
public class DeadlockRetryTransaction {

    static final int MAX_ATTEMPTS = 3;
    private static final int MYSQL_DEADLOCK = 1213;

    /** 재시도 전 대기. 테스트에서 바꿀 수 있게 분리했다. */
    @FunctionalInterface
    interface Backoff {
        void pause(int failedAttempt) throws InterruptedException;
    }

    private final TransactionTemplate template;
    private final int maxAttempts;
    private final Backoff backoff;

    @Autowired
    public DeadlockRetryTransaction(PlatformTransactionManager transactionManager) {
        this(transactionManager, MAX_ATTEMPTS, DeadlockRetryTransaction::jitter);
    }

    DeadlockRetryTransaction(PlatformTransactionManager transactionManager, int maxAttempts, Backoff backoff) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        this.template = new TransactionTemplate(transactionManager);
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
    }

    public <T> T execute(String operation, Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return template.execute(status -> work.get());
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return template.execute(status -> {
                    try {
                        return work.get();
                    } catch (PessimisticLockingFailureException e) {
                        // 작업 SQL에서 난 교착만 표시한다. 커밋·롤백에서 난 예외는 표시되지 않아 재시도 대상이 아니다.
                        if (isDeadlock(e)) {
                            throw new DeadlockVictim(e);
                        }
                        throw e;
                    }
                });
            } catch (DeadlockVictim victim) {
                // 여기 도달했다면 TransactionTemplate이 이 시도의 롤백을 끝냈다(롤백 실패는 다른 예외로 전파된다).
                if (attempt >= maxAttempts) {
                    log.warn("deadlock retries exhausted: operation={}, attempts={}", operation, attempt);
                    throw victim.original;
                }
                log.warn(
                        "deadlock, retrying in a new transaction: operation={}, attempt={}/{}",
                        operation,
                        attempt,
                        maxAttempts);
                try {
                    backoff.pause(attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw victim.original;
                }
            }
        }
    }

    public void run(String operation, Runnable work) {
        execute(operation, () -> {
            work.run();
            return null;
        });
    }

    static boolean isDeadlock(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            // SQLSTATE 40001은 쓰지 않는다. Connector/J는 잠금 대기 초과(1205)도 40001로 보고하는데, 1205는 문장만 롤백하고 50초씩 기다리므로 재시도
            // 대상이 아니다.
            if (cause instanceof SQLException sql && sql.getErrorCode() == MYSQL_DEADLOCK) {
                return true;
            }
        }
        return false;
    }

    /** 콜백 안에서 난 교착을 트랜잭션 경계 밖으로 옮기는 표지. 외부로 새지 않는다. */
    private static final class DeadlockVictim extends RuntimeException {
        private final PessimisticLockingFailureException original;

        DeadlockVictim(PessimisticLockingFailureException original) {
            super(null, original, false, false);
            this.original = original;
        }
    }

    private static void jitter(int failedAttempt) throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextLong(5, 20) * failedAttempt);
    }
}
