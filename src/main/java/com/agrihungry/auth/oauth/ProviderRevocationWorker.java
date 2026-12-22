package com.agrihungry.auth.oauth;

import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Due;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Reason;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Status;
import com.agrihungry.member.domain.SocialProvider;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * outbox의 제공자 연결 폐기를 커밋 뒤에 실행한다(SCRUM-27 §10.3). {@link com.agrihungry.auth.session.WithdrawnSessionCleanup}과 같은 구조에 소유 토큰을 더했다.
 * 빈은 {@code app.oauth.revocation.worker.enabled=true}일 때만 만든다({@link ProviderRevocationWorkerConfig}).
 *
 * <p>한 실행({@link #processDue}):
 *
 * <ol>
 *   <li><b>정리(짧은 트랜잭션, 매번 먼저):</b> token 수령 뒤 {@value #TOKEN_RETENTION_MINUTES}분이 지난 행의 암호문을 상태와 무관하게 지운다(대기·임대 중이면
 *       {@code TERMINAL(EXPIRED_UNCONFIRMED)}, {@code HELD_REJOINED}는 상태 유지). 임대가 끝났고 시도 상한에 이른 행도 닫는다. 대상은 {@code SKIP LOCKED}로
 *       잠근 행만이며(다른 트랜잭션이 잡은 행은 다음 실행), 한 번에 종류별 {@value #SWEEP_LIMIT}개까지.
 *   <li><b>가져가기(짧은 트랜잭션):</b> {@code FOR UPDATE SKIP LOCKED}로 한 행을 잠가 {@code IN_FLIGHT}, 새 난수 {@code claim_token}, {@code lease_until},
 *       {@code attempts + 1}로 바꾸고 커밋한다. 만료된 임대도 회수한다.
 *   <li><b>트랜잭션 밖:</b> 복호화 → 다른 회원의 같은 제공자·subject 활성 연결 확인(짧은 읽기) → 소유·임대·보관 상한 재확인(짧은 읽기) → 제공자 호출. 복호화
 *       실패는 호출 없이 종결, 재가입은 호출 없이 보류, 소유를 잃었거나 상한이 지났으면 보내지 않는다.
 *   <li><b>결과 기록(짧은 트랜잭션):</b> 같은 {@code claim_token}으로 아직 {@code IN_FLIGHT}일 때만 반영한다. 0행이면 임대를 잃은 것이라 아무것도 바꾸지 않는다.
 * </ol>
 *
 * 재시도는 {@link ProviderRevocationOutcome#RETRYABLE}만, 백오프 1·2·4·8·16분, 최대 {@value #MAX_ATTEMPTS}번 가져간다. 전달 보장은 최소 1회다.
 * {@code UNCONFIRMED}·{@code EXPIRED_UNCONFIRMED}·{@code RETRIES_EXHAUSTED}는 폐기 증거가 아니다.
 *
 * <p>로그에는 outbox id·제공자·시도 횟수·분류값만 남긴다. token·암호문·subject·응답 본문·원인 예외는 남기지 않는다.
 */
@Slf4j
public class ProviderRevocationWorker {

    static final long TOKEN_RETENTION_MINUTES = 50;
    /** M-16 token 수령 시각부터의 잠정 보관 상한. 제공자 token 수명을 보장하는 값이 아니다. */
    static final Duration TOKEN_RETENTION = Duration.ofMinutes(TOKEN_RETENTION_MINUTES);
    /** 가져가는 횟수 상한(첫 시도 + 재시도 5번). 임대 회수도 한 번으로 센다. */
    static final int MAX_ATTEMPTS = 6;

    /** 한 번의 정리가 잠그는 행 수의 상한(종류별). */
    static final int SWEEP_LIMIT = 100;

    private static final int CLAIM_TOKEN_BYTES = 16;

    private final ProviderRevocationOutboxMapper outbox;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ProviderTokenCipher cipher;
    private final ProviderRevocationClient client;
    private final Duration lease;
    private final SecureRandom random = new SecureRandom();

    /** 처리 한 건의 결과. {@link #RETRY}·{@link #FAILED}면 이번 실행을 멈춘다(장애 중에 남은 행마다 시간 초과를 기다리지 않는다). */
    enum Result {
        DONE,
        TERMINAL,
        HELD,
        RETRY,
        LEASE_LOST,
        FAILED
    }

    /** 가져간 행. {@code attempts}는 이번 시도를 포함한다. 암호문·subject·소유 토큰은 {@code toString}에 넣지 않는다. */
    private record Claimed(Due row, SocialProvider provider, byte[] claimToken, int attempts) {

        @Override
        public String toString() {
            return "Claimed[id=" + row.id() + ", provider=" + provider + ", attempts=" + attempts + "]";
        }
    }

    /**
     * @param client 운영은 {@link ProviderRevocationClient#ProviderRevocationClient(OAuthProperties.Client)}(고정 주소). 테스트는 loopback을
     *     가리키는 클라이언트를 넣는다
     * @param lease 임대 길이. 호출 상한(연결 3초 + 읽기 5초)보다 충분히 길어야 한다
     */
    public ProviderRevocationWorker(
            ProviderRevocationOutboxMapper outbox,
            TransactionTemplate tx,
            Clock clock,
            ProviderTokenCipher cipher,
            ProviderRevocationClient client,
            Duration lease) {
        this.outbox = Objects.requireNonNull(outbox);
        this.tx = Objects.requireNonNull(tx);
        this.clock = Objects.requireNonNull(clock);
        this.cipher = Objects.requireNonNull(cipher);
        this.client = Objects.requireNonNull(client);
        this.lease = Objects.requireNonNull(lease);
    }

    /**
     * 정리 뒤 처리 시각이 된 행을 하나씩 처리한다. 정리·가져가기의 DB 오류는 호출자에게 던진다.
     *
     * <p><b>트랜잭션 밖에서만 부른다</b>(스케줄러·테스트의 직접 호출). 짧은 트랜잭션은 {@code REQUIRED}라 호출자 트랜잭션이 있으면 그 안에 합류해 제공자 호출 동안 DB
     * 트랜잭션·커넥션을 쥐게 되므로, 실제 트랜잭션 안의 호출은 아무것도 하지 않고 거부한다.
     *
     * @param maxBatch 이번 실행에서 가져갈 행 수의 상한
     * @return 이번 실행에서 가져간 행 수
     * @throws IllegalStateException 실제 트랜잭션 안에서 불렀다(정리·가져가기·호출 없음)
     */
    public int processDue(int maxBatch) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("provider revocation worker must run outside a transaction");
        }
        int expired = sweep();
        if (expired > 0) {
            log.info("provider revocation ciphertext cleared by retention. rows={}", expired);
        }
        int claimed = 0;
        for (int i = 0; i < maxBatch; i++) {
            Optional<Claimed> next = claim();
            if (next.isEmpty()) {
                break;
            }
            claimed++;
            Result result = process(next.get());
            if (result == Result.RETRY || result == Result.FAILED) {
                break;
            }
        }
        return claimed;
    }

    /** {@code attempts}번째 실패 뒤의 대기: 1·2·4·8·16분. */
    static Duration backoff(int attempts) {
        return Duration.ofMinutes(1L << Math.min(Math.max(attempts - 1, 0), MAX_ATTEMPTS - 2));
    }

    /**
     * 보관 상한·시도 상한 정리. 대상 id를 {@code SKIP LOCKED}로 최대 {@value #SWEEP_LIMIT}개씩 잠근 뒤 그 id만 갱신하므로, 다른 작업자가 잡은 행을 기다리지 않는다. 건너뛴
     * 행과 남은 적체는 다음 실행에서 지운다(그 사이 호출은 가져가기·보내기 직전 확인의 보관 상한 조건이 막는다).
     */
    private int sweep() {
        return inShortTx(() -> {
            LocalDateTime now = now();
            int expired = outbox.expire(outbox.lockExpired(now.minus(TOKEN_RETENTION), SWEEP_LIMIT), now);
            int exhausted = outbox.exhaustAbandoned(outbox.lockAbandoned(now, MAX_ATTEMPTS, SWEEP_LIMIT), now);
            return expired + exhausted;
        });
    }

    private Optional<Claimed> claim() {
        return tx.execute(status -> {
            LocalDateTime now = now();
            Optional<Due> due = outbox.lockNextDue(now, now.minus(TOKEN_RETENTION), MAX_ATTEMPTS);
            if (due.isEmpty()) {
                return Optional.<Claimed>empty();
            }
            byte[] claimToken = new byte[CLAIM_TOKEN_BYTES];
            random.nextBytes(claimToken);
            outbox.claim(due.get().id(), claimToken, now.plus(lease), now);
            SocialProvider provider = SocialProvider.valueOf(due.get().provider());
            return Optional.of(
                    new Claimed(due.get(), provider, claimToken, due.get().attempts() + 1));
        });
    }

    /** 예외를 던지지 않는다. */
    private Result process(Claimed claimed) {
        Due row = claimed.row();
        String token;
        try {
            token = cipher.decrypt(claimed.provider(), row.memberId(), row.tokenCiphertext());
        } catch (ProviderTokenCipherException e) {
            log.error(
                    "provider revocation token unreadable; closed without request. id={} provider={} cause={}",
                    row.id(),
                    claimed.provider(),
                    e.reason());
            return terminal(claimed, Reason.KEY_UNAVAILABLE);
        }
        try {
            if (inShortTx(() -> outbox.hasOtherActiveLink(row.provider(), row.subject(), row.memberId()))) {
                log.warn(
                        "provider revocation held: same provider account rejoined. id={} provider={}",
                        row.id(),
                        claimed.provider());
                return finish(claimed, Status.HELD_REJOINED, Reason.REJOINED, true, null, Result.HELD);
            }
        } catch (RuntimeException e) {
            log.warn(
                    "provider revocation rejoin check failed; lease expiry will retry. id={} cause={}",
                    row.id(),
                    e.getClass().getSimpleName());
            return Result.FAILED;
        }
        if (!stillOwned(claimed)) {
            return Result.LEASE_LOST;
        }
        ProviderRevocationOutcome outcome;
        try {
            outcome = client.revoke(claimed.provider(), token);
        } catch (RuntimeException e) {
            log.warn(
                    "provider revocation call failed unexpectedly. id={} provider={} cause={}",
                    row.id(),
                    claimed.provider(),
                    e.getClass().getSimpleName());
            outcome = ProviderRevocationOutcome.RETRYABLE;
        }
        return switch (outcome) {
            case REVOKED -> finish(claimed, Status.DONE, null, false, null, Result.DONE);
            case TERMINAL_UNCONFIRMED -> terminal(claimed, Reason.UNCONFIRMED);
            case TERMINAL_CONFIG -> terminal(claimed, Reason.CONFIG);
            case RETRYABLE -> retry(claimed);
        };
    }

    /**
     * 보내기 직전 확인(짧은 읽기): 아직 같은 소유 토큰으로 {@code IN_FLIGHT}이고 임대·보관 상한이 남았는지. 가져가기 뒤 복호화·재가입 확인 사이에 다른 작업자의 회수나
     * 보관 상한 정리가 있었으면 보내지 않는다. 확인과 HTTP 요청 사이의 경합(이 직후 임대 만료·회수)은 남으며, 그때는 같은 token이 한 번 더 갈 수 있다(최소 1회 전달).
     * 결과 기록은 소유 토큰 조건이라 상태는 한 번만 바뀐다.
     */
    private boolean stillOwned(Claimed claimed) {
        try {
            boolean owned = inShortTx(() -> {
                LocalDateTime now = now();
                return outbox.isStillOwned(claimed.row().id(), claimed.claimToken(), now, now.minus(TOKEN_RETENTION));
            });
            if (owned) {
                return true;
            }
            log.warn(
                    "provider revocation lease lost or token expired before request; skipped. id={} provider={}",
                    claimed.row().id(),
                    claimed.provider());
        } catch (RuntimeException e) {
            log.warn(
                    "provider revocation ownership check failed; lease expiry will retry. id={} cause={}",
                    claimed.row().id(),
                    e.getClass().getSimpleName());
        }
        return false;
    }

    private Result terminal(Claimed claimed, Reason reason) {
        return finish(claimed, Status.TERMINAL, reason, false, null, Result.TERMINAL);
    }

    private Result retry(Claimed claimed) {
        if (claimed.attempts() >= MAX_ATTEMPTS) {
            log.warn(
                    "provider revocation retries exhausted. id={} provider={} attempts={}",
                    claimed.row().id(),
                    claimed.provider(),
                    claimed.attempts());
            return terminal(claimed, Reason.RETRIES_EXHAUSTED);
        }
        LocalDateTime next = now().plus(backoff(claimed.attempts()));
        log.info(
                "provider revocation will retry. id={} provider={} attempts={}",
                claimed.row().id(),
                claimed.provider(),
                claimed.attempts());
        return finish(claimed, Status.PENDING, Reason.RETRYABLE, true, next, Result.RETRY);
    }

    private Result finish(
            Claimed claimed,
            Status status,
            Reason reason,
            boolean keepCiphertext,
            LocalDateTime nextAttemptAt,
            Result result) {
        int updated;
        try {
            updated = inShortTx(() -> outbox.finish(
                    claimed.row().id(), claimed.claimToken(), status, reason, keepCiphertext, nextAttemptAt, now()));
        } catch (RuntimeException e) {
            log.warn(
                    "provider revocation result not recorded; lease expiry will retry. id={} cause={}",
                    claimed.row().id(),
                    e.getClass().getSimpleName());
            return Result.FAILED;
        }
        if (updated == 0) {
            log.warn(
                    "provider revocation lease lost; result discarded. id={} provider={} status={}",
                    claimed.row().id(),
                    claimed.provider(),
                    status);
            return Result.LEASE_LOST;
        }
        if (result == Result.DONE) {
            log.info(
                    "provider revocation accepted. id={} provider={}",
                    claimed.row().id(),
                    claimed.provider());
        }
        return result;
    }

    /** 가져가기 뒤의 DB 호출은 문장마다 짧은 트랜잭션으로 실행한다({@code docs/db/mybatis.md} 9.1). */
    private <T> T inShortTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
