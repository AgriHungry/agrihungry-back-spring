package com.agrihungry.notification.stream;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.AccessAuthenticator;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.global.config.ConditionalOnServiceInstance;
import com.agrihungry.global.exception.RateLimitExceededException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 열린 알림 SSE 연결(N-5)의 등록·신호·인증 재확인·정리. 계약은 {@code docs/db/notification.md} §8.
 *
 * <ul>
 *   <li>신호는 "다시 조회하라"는 뜻뿐이며 저장·재전송하지 않는다. 연결 직후 한 번 보내 끊긴 동안의 변화를 FE가 N-1·N-2로 복구하게 한다.
 *   <li><b>모든 쓰기 전에</b> access token 만료(현재 시계)와 {@link AccessAuthenticator}(Redis 세션·MySQL 회원·authVersion)를 확인한다. 거부·오류·
 *       확인 지연({@code staleAfter})은 모두 연결 종료다.
 *   <li>타이머 스레드 1개는 저장소·소켓을 건드리지 않는다. 확인과 전송은 고정 크기 풀에서 하며 연결당 대기·실행 작업은 하나뿐이다.
 *   <li>Spring의 {@code send}와 {@code complete}는 같은 잠금을 쓰므로, 전송 중인 연결의 {@code complete}는 전송한 스레드에 맡긴다.
 *   <li>같은 인스턴스 안의 연결에만 전달한다. 여러 인스턴스로 늘리면 인스턴스 간 전달 수단이 필요하다.
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnServiceInstance
@EnableConfigurationProperties(NotificationStreamProperties.class)
public class NotificationStreams implements SmartLifecycle {

    static final String EVENT_NAME = "notification-change";
    static final String EVENT_DATA = "{}";
    static final String HEARTBEAT_COMMENT = "hb";

    /** 서블릿 비동기 타임아웃은 만료 확인이 동작하지 않을 때의 안전망이라 token 만료보다 늦게 둔다. */
    private static final Duration TIMEOUT_GRACE = Duration.ofSeconds(10);

    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(2);

    private final AccessAuthenticator authenticator;
    private final Clock clock;
    private final NotificationStreamProperties properties;
    private final LongFunction<SseEmitter> emitters;
    private final LongSupplier nanoTime;

    /** {@code byMember}·{@code size}·{@code running}·실행기를 보호한다. 잠근 채로 입출력하지 않는다. */
    private final Object registry = new Object();

    private final Map<Long, Set<Connection>> byMember = new HashMap<>();
    private int size;
    private volatile boolean running;
    private ScheduledExecutorService timer;
    private ThreadPoolExecutor workers;

    @Autowired
    public NotificationStreams(
            AccessAuthenticator authenticator, Clock clock, NotificationStreamProperties properties) {
        this(authenticator, clock, properties, SseEmitter::new, System::nanoTime);
    }

    NotificationStreams(
            AccessAuthenticator authenticator,
            Clock clock,
            NotificationStreamProperties properties,
            LongFunction<SseEmitter> emitters,
            LongSupplier nanoTime) {
        this.authenticator = authenticator;
        this.clock = clock;
        this.properties = properties;
        this.emitters = emitters;
        this.nanoTime = nanoTime;
    }

    // ---------------------------------------------------------------- 연결

    /**
     * 인증을 통과한 요청의 스트림을 연다. 종료 중이면 곧바로 끝나는 스트림을 돌려준다(클라이언트는 다시 연결한다).
     *
     * @throws RateLimitExceededException 전체 또는 회원당 상한 초과(429)
     */
    public SseEmitter open(AuthenticatedMember principal) {
        Duration remaining = Duration.between(clock.instant(), principal.accessExpiresAt());
        long timeout = Math.max(0, remaining.toMillis()) + TIMEOUT_GRACE.toMillis();
        Connection connection = new Connection(principal, emitters.apply(timeout), nanoTime.getAsLong());
        connection.emitter.onCompletion(() -> discard(connection));
        connection.emitter.onError(error -> discard(connection));
        connection.emitter.onTimeout(() -> close(connection));
        synchronized (registry) {
            if (!running) {
                connection.closed.set(true);
                connection.emitter.complete();
                return connection.emitter;
            }
            Set<Connection> own = byMember.get(principal.memberId());
            if (size >= properties.maxConnections() || own != null && own.size() >= properties.maxPerMember()) {
                throw new RateLimitExceededException(properties.revalidate().toSeconds());
            }
            byMember.computeIfAbsent(principal.memberId(), id -> new LinkedHashSet<>())
                    .add(connection);
            size++;
        }
        request(connection);
        return connection.emitter;
    }

    /** 커밋된 알림의 수신자에게 신호를 예약한다. 호출한 쓰기 요청에는 어떤 실패도 전달하지 않는다. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStored(NotificationsStored event) {
        signalSafely(event.recipientIds());
    }

    /** 읽음 처리가 커밋된 회원의 연결에 같은 신호를 예약한다. N-4는 트랜잭션 없이 자동 커밋하므로 {@code fallbackExecution}이 필요하다. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRead(NotificationsRead event) {
        signalSafely(List.of(event.recipientId()));
    }

    private void signalSafely(List<Long> recipientIds) {
        try {
            signal(recipientIds);
        } catch (RuntimeException e) {
            log.error("notification signal dropped. cause={}", e.getClass().getSimpleName());
        }
    }

    void signal(List<Long> recipientIds) {
        List<Connection> targets = new ArrayList<>();
        synchronized (registry) {
            for (long recipient : recipientIds) {
                targets.addAll(byMember.getOrDefault(recipient, Set.of()));
            }
        }
        for (Connection connection : targets) {
            connection.signalPending.set(true);
            request(connection);
        }
    }

    int openCount() {
        synchronized (registry) {
            return size;
        }
    }

    // ---------------------------------------------------------------- 확인·전송

    /** 타이머. 만료·확인 지연은 여기서 바로 닫고, 예정된 확인·heartbeat는 작업 풀에 맡긴다. */
    void tick() {
        try {
            long now = nanoTime.getAsLong();
            for (Connection connection : snapshot()) {
                if (expired(connection.principal)) {
                    close(connection);
                } else if (now - connection.validatedAt
                        >= properties.staleAfter().toNanos()) {
                    log.warn("notification stream closed. cause=revalidation-stale");
                    close(connection);
                } else if (connection.signalPending.get()
                        || now - connection.validatedAt
                                >= properties.revalidate().toNanos()
                        || now - connection.writtenAt >= properties.heartbeat().toNanos()) {
                    request(connection);
                }
            }
        } catch (RuntimeException e) {
            // 예외가 새면 이후 주기가 모두 취소된다.
            log.error("notification stream tick failed. cause={}", e.getClass().getSimpleName());
        }
    }

    private void request(Connection connection) {
        if (connection.closed.get() || !connection.queued.compareAndSet(false, true)) {
            return;
        }
        ThreadPoolExecutor pool;
        synchronized (registry) {
            pool = workers;
        }
        try {
            if (pool == null) {
                connection.queued.set(false);
                return;
            }
            pool.execute(() -> serve(connection));
        } catch (RejectedExecutionException e) {
            // 다음 tick이 다시 시도하고, 계속 밀리면 staleAfter가 닫는다.
            connection.queued.set(false);
        }
    }

    private void serve(Connection connection) {
        try {
            if (connection.closed.get()) {
                return;
            }
            long startedAt = nanoTime.getAsLong();
            if (!stillAuthenticated(connection.principal)) {
                close(connection);
                return;
            }
            connection.validatedAt = startedAt;
            boolean signal = connection.signalPending.getAndSet(false);
            if (signal
                    || nanoTime.getAsLong() - connection.writtenAt
                            >= properties.heartbeat().toNanos()) {
                write(connection, signal);
            }
        } finally {
            connection.queued.set(false);
            // 처리 중에 도착한 신호를 놓치지 않는다.
            if (connection.signalPending.get()) {
                request(connection);
            }
        }
    }

    private boolean stillAuthenticated(AuthenticatedMember principal) {
        if (expired(principal)) {
            return false;
        }
        try {
            VerifiedAccessToken token = new VerifiedAccessToken(
                    principal.memberId(),
                    principal.sessionId(),
                    principal.authVersion(),
                    principal.accessExpiresAt(),
                    false);
            // 확인에 걸린 시간 동안 만료될 수 있어 한 번 더 본다.
            return authenticator.authenticate(token).isAuthenticated() && !expired(principal);
        } catch (RuntimeException e) {
            log.warn("notification stream closed. cause={}", e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean expired(AuthenticatedMember principal) {
        return !clock.instant().isBefore(principal.accessExpiresAt());
    }

    private void write(Connection connection, boolean signal) {
        connection.io.lock();
        try {
            if (connection.closed.get() || expired(connection.principal)) {
                return;
            }
            connection.emitter.send(
                    signal
                            ? SseEmitter.event().name(EVENT_NAME).data(EVENT_DATA)
                            : SseEmitter.event().comment(HEARTBEAT_COMMENT));
            connection.writtenAt = nanoTime.getAsLong();
        } catch (IOException e) {
            // 클라이언트가 끊었다. 컨테이너가 오류 통지로 요청을 끝내므로 complete를 부르지 않는다.
            discard(connection);
        } catch (RuntimeException e) {
            log.warn("notification stream write failed. cause={}", e.getClass().getSimpleName());
            close(connection);
        } finally {
            connection.io.unlock();
            if (connection.closed.get()) {
                complete(connection);
            }
        }
    }

    // ---------------------------------------------------------------- 정리

    /** 서버가 끝낸다. */
    private void close(Connection connection) {
        if (remove(connection)) {
            complete(connection);
        }
    }

    /** 컨테이너가 이미 끝냈거나 끝낼 연결: 목록에서만 뺀다. */
    private void discard(Connection connection) {
        connection.completed.set(true);
        remove(connection);
    }

    private boolean remove(Connection connection) {
        if (!connection.closed.compareAndSet(false, true)) {
            return false;
        }
        synchronized (registry) {
            Set<Connection> own = byMember.get(connection.principal.memberId());
            if (own != null && own.remove(connection)) {
                size--;
                if (own.isEmpty()) {
                    byMember.remove(connection.principal.memberId());
                }
            }
        }
        return true;
    }

    /** 전송 중이면 기다리지 않는다. 전송한 스레드가 잠금을 푼 뒤 {@code closed}를 보고 다시 부른다. */
    private void complete(Connection connection) {
        if (connection.io.isHeldByCurrentThread() || !connection.io.tryLock()) {
            return;
        }
        try {
            if (connection.completed.compareAndSet(false, true)) {
                connection.emitter.complete();
            }
        } catch (RuntimeException e) {
            log.warn(
                    "notification stream completion failed. cause={}",
                    e.getClass().getSimpleName());
        } finally {
            connection.io.unlock();
        }
    }

    private List<Connection> snapshot() {
        synchronized (registry) {
            return byMember.values().stream().flatMap(Set::stream).toList();
        }
    }

    // ---------------------------------------------------------------- 수명 주기

    /*
     * phase는 SmartLifecycle 기본값(가장 큼)이다. 웹 서버의 graceful shutdown보다 먼저 멈춰야 열린 스트림이 종료 대기 시간을 다 쓰지 않는다.
     */

    @Override
    public void start() {
        synchronized (registry) {
            if (running) {
                return;
            }
            workers = new ThreadPoolExecutor(
                    properties.workers(),
                    properties.workers(),
                    0,
                    TimeUnit.SECONDS,
                    // 연결당 작업이 하나이므로 상한은 연결 상한이면 충분하고, 닫힌 연결의 남은 작업 몫을 더 둔다.
                    new ArrayBlockingQueue<>(properties.maxConnections() * 2),
                    daemon("notification-stream-"));
            timer = Executors.newSingleThreadScheduledExecutor(daemon("notification-stream-timer-"));
            long period = properties.tick().toNanos();
            timer.scheduleWithFixedDelay(this::tick, period, period, TimeUnit.NANOSECONDS);
            running = true;
        }
    }

    @Override
    public void stop() {
        ScheduledExecutorService stoppingTimer;
        ThreadPoolExecutor stoppingWorkers;
        synchronized (registry) {
            if (!running) {
                return;
            }
            running = false;
            stoppingTimer = timer;
            stoppingWorkers = workers;
            timer = null;
            workers = null;
        }
        stoppingTimer.shutdownNow();
        snapshot().forEach(this::close);
        stoppingWorkers.shutdown();
        try {
            if (!stoppingWorkers.awaitTermination(SHUTDOWN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                stoppingWorkers.shutdownNow();
            }
        } catch (InterruptedException e) {
            stoppingWorkers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private static ThreadFactory daemon(String prefix) {
        return Thread.ofPlatform().daemon().name(prefix, 0).factory();
    }

    private static final class Connection {
        private final AuthenticatedMember principal;
        private final SseEmitter emitter;
        private final ReentrantLock io = new ReentrantLock();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();
        private final AtomicBoolean queued = new AtomicBoolean();
        /** 처음 값 true: 연결 직후 신호를 한 번 보낸다. */
        private final AtomicBoolean signalPending = new AtomicBoolean(true);

        /** 마지막으로 성공한 인증 확인을 시작한 시각. 처음에는 요청 필터의 확인이다. */
        private volatile long validatedAt;

        private volatile long writtenAt;

        private Connection(AuthenticatedMember principal, SseEmitter emitter, long now) {
            this.principal = principal;
            this.emitter = emitter;
            this.validatedAt = now;
            this.writtenAt = now;
        }
    }
}
