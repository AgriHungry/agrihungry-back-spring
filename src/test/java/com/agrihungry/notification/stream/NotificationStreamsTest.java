package com.agrihungry.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.AccessAuthenticator;
import com.agrihungry.auth.service.AccessAuthenticator.Outcome;
import com.agrihungry.auth.service.AccessAuthenticator.Status;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.RateLimitExceededException;
import com.agrihungry.member.domain.MemberRole;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 등록기의 수명 주기·경합·정리. 인증과 emitter는 가짜이며 시계는 직접 움직인다(실제 HTTP·저장소는 통합 테스트). */
class NotificationStreamsTest {

    private static final String SIGNAL = "event:notification-change\ndata: {}\n\n";
    private static final String HEARTBEAT = ":hb\n\n";

    private final MutableClock clock = new MutableClock();
    private final AtomicLong nanos = new AtomicLong();
    private final AccessAuthenticator authenticator = mock(AccessAuthenticator.class);
    private final Set<String> revoked = ConcurrentHashMap.newKeySet();
    private final List<FakeEmitter> emitters = new CopyOnWriteArrayList<>();
    private final List<CountDownLatch> latches = new ArrayList<>();
    private NotificationStreams streams;

    @AfterEach
    void tearDown() {
        latches.forEach(CountDownLatch::countDown);
        if (streams != null) {
            streams.stop();
        }
    }

    /** 운영 기본 시간(15s·5s·15s). 타이머는 사실상 끄고 {@code tick()}을 직접 부른다. */
    private NotificationStreams start(int maxConnections, int maxPerMember, int workers) {
        when(authenticator.authenticate(any(VerifiedAccessToken.class))).thenAnswer(call -> {
            VerifiedAccessToken token = call.getArgument(0);
            return revoked.contains(token.sessionId()) ? outcome(Status.UNAUTHORIZED) : outcome(Status.AUTHENTICATED);
        });
        NotificationStreamProperties properties = new NotificationStreamProperties(
                Duration.ofSeconds(15),
                Duration.ofSeconds(5),
                Duration.ofSeconds(15),
                Duration.ofHours(1),
                maxConnections,
                maxPerMember,
                workers);
        streams = new NotificationStreams(
                authenticator,
                clock,
                properties,
                ignored -> {
                    FakeEmitter emitter = new FakeEmitter();
                    emitters.add(emitter);
                    return emitter;
                },
                nanos::get);
        streams.start();
        return streams;
    }

    private FakeEmitter open(long memberId, String session) {
        FakeEmitter emitter = (FakeEmitter) streams.open(principal(memberId, session));
        await().until(() -> !emitter.sent.isEmpty());
        return emitter;
    }

    private AuthenticatedMember principal(long memberId, String session) {
        return new AuthenticatedMember(
                memberId, session, 0, MemberRole.USER, clock.instant().plus(Duration.ofMinutes(30)));
    }

    private static Outcome outcome(Status status) {
        return new Outcome(status, null);
    }

    private void at(Duration elapsed) {
        nanos.set(elapsed.toNanos());
    }

    @Test
    @DisplayName("연결 직후 신호 한 번, 이후 신호는 수신자의 연결에만")
    void signalsOnlyRecipient() {
        start(10, 5, 2);
        FakeEmitter first = open(1, "a");
        FakeEmitter other = open(2, "b");

        assertThat(first.sent).containsExactly(SIGNAL);
        streams.signal(List.of(1L, 99L));
        await().until(() -> first.sent.size() == 2);
        assertThat(other.sent).containsExactly(SIGNAL);
    }

    @Test
    @DisplayName("재확인 상한: 5초 전에는 저장소를 다시 보지 않고, 5초에 폐기된 세션만 닫는다")
    void revalidatesAtFiveSeconds() {
        start(10, 5, 2);
        FakeEmitter gone = open(1, "a");
        FakeEmitter kept = open(1, "b");
        revoked.add("a");

        at(Duration.ofSeconds(5).minusNanos(1));
        streams.tick();
        verify(authenticator, after(200).times(2)).authenticate(any(VerifiedAccessToken.class));
        assertThat(streams.openCount()).isEqualTo(2);

        at(Duration.ofSeconds(5));
        streams.tick();
        await().until(() -> gone.completions.get() == 1);
        verify(authenticator, timeout(2000).times(4)).authenticate(any(VerifiedAccessToken.class));
        assertThat(kept.completions.get()).isZero();
        assertThat(streams.openCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("만료: 만료 직전까지 유지하고, 만료 시각의 tick이 저장소 호출 없이 바로 닫는다")
    void closesAtExpiryByCurrentClock() {
        start(10, 5, 2);
        FakeEmitter emitter = open(1, "a");

        clock.advance(Duration.ofMinutes(30).minusNanos(1));
        streams.tick();
        assertThat(emitter.completions.get()).isZero();

        clock.advance(Duration.ofNanos(1));
        streams.tick();
        assertThat(emitter.completions.get()).isEqualTo(1);
        assertThat(streams.openCount()).isZero();
        verify(authenticator, times(1)).authenticate(any(VerifiedAccessToken.class));
    }

    @Test
    @DisplayName("폐기·만료 뒤의 신호는 보내지 않고 닫는다")
    void noSignalAfterRevocationOrExpiry() {
        start(10, 5, 2);
        FakeEmitter revokedStream = open(1, "a");
        revoked.add("a");
        streams.signal(List.of(1L));
        await().until(() -> revokedStream.completions.get() == 1);
        assertThat(revokedStream.sent).containsExactly(SIGNAL);

        FakeEmitter expired = open(2, "b");
        clock.advance(Duration.ofMinutes(30));
        streams.signal(List.of(2L));
        await().until(() -> expired.completions.get() == 1);
        assertThat(expired.sent).containsExactly(SIGNAL);
    }

    @Test
    @DisplayName("확인 중에 만료되면 확인이 성공해도 보내지 않는다")
    void expiryDuringValidation() {
        start(10, 5, 1);
        FakeEmitter emitter = open(1, "a");
        when(authenticator.authenticate(any(VerifiedAccessToken.class))).thenAnswer(call -> {
            clock.advance(Duration.ofMinutes(31));
            return outcome(Status.AUTHENTICATED);
        });

        streams.signal(List.of(1L));
        await().until(() -> emitter.completions.get() == 1);
        assertThat(emitter.sent).containsExactly(SIGNAL);
    }

    @Test
    @DisplayName("인증 저장소 오류(503)나 예기치 않은 예외면 열린 스트림을 닫는다")
    void closesWhenBackendFails() {
        start(10, 5, 2);
        FakeEmitter unavailable = open(1, "a");
        when(authenticator.authenticate(any(VerifiedAccessToken.class)))
                .thenThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE));
        streams.signal(List.of(1L));
        await().until(() -> unavailable.completions.get() == 1);

        // 다음 연결: 같은 가짜가 다른 예외를 던진다.
        FakeEmitter broken = (FakeEmitter) streams.open(principal(2, "b"));
        await().until(() -> broken.completions.get() == 1);
        assertThat(broken.sent).isEmpty();
        assertThat(streams.openCount()).isZero();
    }

    @Test
    @DisplayName("작업 풀이 모두 멈춰도 신호 호출은 막히지 않고, 타이머가 staleAfter에 닫는다")
    void saturatedWorkersDoNotBlockCommitPathOrTimer() throws Exception {
        start(10, 5, 1);
        FakeEmitter first = open(1, "a");
        FakeEmitter second = open(2, "b");
        CountDownLatch release = latch();
        CountDownLatch entered = new CountDownLatch(1);
        when(authenticator.authenticate(any(VerifiedAccessToken.class))).thenAnswer(call -> {
            entered.countDown();
            release.await();
            return outcome(Status.AUTHENTICATED);
        });
        streams.signal(List.of(1L));
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        long started = System.nanoTime();
        for (int i = 0; i < 10_000; i++) {
            streams.onStored(new NotificationsStored(List.of(1L, 2L)));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));

        at(Duration.ofSeconds(15).minusNanos(1));
        streams.tick();
        assertThat(streams.openCount()).isEqualTo(2);
        at(Duration.ofSeconds(15));
        streams.tick();
        assertThat(streams.openCount()).isZero();
        assertThat(first.completions.get()).isEqualTo(1);
        assertThat(second.completions.get()).isEqualTo(1);

        release.countDown();
        // 뒤늦게 끝난 확인은 닫힌 연결에 쓰지 않는다.
        verify(authenticator, after(300).atMost(3)).authenticate(any(VerifiedAccessToken.class));
        assertThat(first.sent).containsExactly(SIGNAL);
        assertThat(second.sent).containsExactly(SIGNAL);
    }

    @Test
    @DisplayName("읽음 신호는 그 회원의 모든 연결에만 같은 이벤트로 가고, 전달 실패는 호출자에게 새지 않는다")
    void readSignalsOnlyThatMember() {
        start(10, 5, 2);
        FakeEmitter first = open(1, "a");
        FakeEmitter second = open(1, "b");
        FakeEmitter other = open(2, "c");
        await().until(() -> first.sent.size() == 1 && second.sent.size() == 1 && other.sent.size() == 1);

        streams.onRead(new NotificationsRead(1L));

        await().until(() -> first.sent.size() == 2 && second.sent.size() == 2);
        assertThat(first.sent).containsExactly(SIGNAL, SIGNAL);
        assertThat(second.sent).containsExactly(SIGNAL, SIGNAL);
        assertThat(other.sent).containsExactly(SIGNAL);

        NotificationStreams failing = spy(streams);
        doThrow(new IllegalStateException("delivery")).when(failing).signal(anyList());
        assertThatCode(() -> failing.onRead(new NotificationsRead(1L))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("처리 중에 몰린 신호는 하나로 합쳐지되 잃지 않는다")
    void coalescesSignalsWithoutLosingThem() throws Exception {
        start(10, 5, 2);
        FakeEmitter emitter = open(1, "a");
        CountDownLatch release = latch();
        CountDownLatch writing = new CountDownLatch(1);
        emitter.beforeSend = () -> {
            writing.countDown();
            release.await();
        };
        streams.signal(List.of(1L));
        assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue();
        for (int i = 0; i < 100; i++) {
            streams.signal(List.of(1L));
        }
        release.countDown();

        await().until(() -> emitter.sent.size() == 3);
        verify(authenticator, after(300).times(3)).authenticate(any(VerifiedAccessToken.class));
        assertThat(emitter.sent).containsExactly(SIGNAL, SIGNAL, SIGNAL);
    }

    @Test
    @DisplayName("15초 동안 쓴 것이 없으면 확인 뒤 heartbeat comment를 보낸다")
    void heartbeat() {
        start(10, 5, 1);
        FakeEmitter emitter = open(1, "a");
        for (int seconds : new int[] {5, 10, 15}) {
            at(Duration.ofSeconds(seconds));
            int expected = 1 + seconds / 5;
            await().until(() -> {
                streams.tick();
                return validations() >= expected;
            });
        }
        await().until(() -> emitter.sent.size() == 2);
        assertThat(emitter.sent).containsExactly(SIGNAL, HEARTBEAT);
    }

    @Test
    @DisplayName("전송 중 멈춘 연결: 타이머와 종료는 기다리지 않고, complete는 전송이 끝난 뒤 한 번")
    void blockedSendDoesNotBlockTimer() throws Exception {
        start(10, 5, 1);
        FakeEmitter emitter = open(1, "a");
        CountDownLatch release = latch();
        CountDownLatch writing = new CountDownLatch(1);
        emitter.beforeSend = () -> {
            writing.countDown();
            release.await();
        };
        streams.signal(List.of(1L));
        assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue();

        clock.advance(Duration.ofMinutes(30));
        streams.tick();
        assertThat(streams.openCount()).isZero();
        assertThat(emitter.completions.get()).isZero();

        release.countDown();
        await().until(() -> emitter.completions.get() == 1);
    }

    @Test
    @DisplayName("전송 IOException: 목록에서 빼고 complete는 컨테이너에 맡긴다. 그 밖의 전송 실패: 닫는다")
    void sendFailures() {
        start(10, 5, 2);
        FakeEmitter disconnected = open(1, "a");
        FakeEmitter broken = open(2, "b");
        disconnected.beforeSend = () -> {
            throw new IOException("broken pipe");
        };
        broken.beforeSend = () -> {
            throw new IllegalStateException("already completed");
        };

        assertThatCode(() -> streams.signal(List.of(1L, 2L))).doesNotThrowAnyException();

        await().until(() -> streams.openCount() == 0 && broken.completions.get() == 1);
        assertThat(disconnected.completions.get()).isZero();
    }

    @Test
    @DisplayName("컨테이너의 완료·오류 통지는 연결을 정리하고, 타임아웃 통지는 완료시킨다")
    void containerCallbacks() {
        start(10, 5, 2);
        FakeEmitter completed = open(1, "a");
        FakeEmitter failed = open(1, "b");
        FakeEmitter timedOut = open(1, "c");

        completed.completionCallback.run();
        failed.errorCallback.accept(new IOException("reset"));
        timedOut.timeoutCallback.run();
        completed.completionCallback.run();

        assertThat(streams.openCount()).isZero();
        assertThat(completed.completions.get()).isZero();
        assertThat(failed.completions.get()).isZero();
        assertThat(timedOut.completions.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("회원당·전체 상한은 429, 정리되면 다시 열 수 있다")
    void limits() {
        start(3, 2, 2);
        FakeEmitter first = open(1, "a");
        open(1, "b");
        assertThatThrownBy(() -> streams.open(principal(1, "c"))).isInstanceOf(RateLimitExceededException.class);
        open(2, "d");
        assertThatThrownBy(() -> streams.open(principal(3, "e"))).isInstanceOf(RateLimitExceededException.class);

        first.completionCallback.run();
        open(1, "f");
        assertThat(streams.openCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("동시 열기·신호·종료 통지에서 상한을 지키고 남는 연결이 없으며 complete는 최대 한 번")
    void concurrentLifecycle() throws Exception {
        start(20, 5, 4);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger accepted = new AtomicInteger();
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                int n = i;
                tasks.add(pool.submit(() -> {
                    try {
                        FakeEmitter emitter = (FakeEmitter) streams.open(principal(n % 7, "s" + n));
                        accepted.incrementAndGet();
                        assertThat(streams.openCount()).isLessThanOrEqualTo(20);
                        streams.signal(List.of((long) (n % 7)));
                        if (n % 3 == 0) {
                            revoked.add("s" + n);
                            streams.signal(List.of((long) (n % 7)));
                        } else {
                            emitter.completionCallback.run();
                        }
                    } catch (RateLimitExceededException expected) {
                        // 상한에 닿은 시도
                    }
                    streams.tick();
                }));
            }
            for (Future<?> task : tasks) {
                task.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(accepted.get()).isPositive();
        // 큐 포화로 건너뛴 확인은 다음 tick이 다시 맡긴다.
        await().until(() -> {
            streams.tick();
            return streams.openCount() == 0;
        });
        assertThat(emitters).allSatisfy(e -> assertThat(e.completions.get()).isLessThanOrEqualTo(1));
    }

    @Test
    @DisplayName("종료는 모든 스트림을 끝내고 스레드를 정리하며, 종료 중 연결은 바로 끝난다. 다시 시작할 수 있다")
    void shutdownAndRestart() {
        // 같은 JVM의 캐시된 Spring 컨텍스트 스레드는 빼고, 이 테스트가 만든 것만 본다.
        Set<Thread> before = liveStreamThreads();
        start(10, 5, 2);
        FakeEmitter emitter = open(1, "a");

        streams.stop();
        streams.stop();

        assertThat(emitter.completions.get()).isEqualTo(1);
        assertThat(streams.openCount()).isZero();
        FakeEmitter late = (FakeEmitter) streams.open(principal(1, "b"));
        assertThat(late.completions.get()).isEqualTo(1);
        assertThat(streams.openCount()).isZero();
        assertThatCode(() -> streams.onStored(new NotificationsStored(List.of(1L))))
                .doesNotThrowAnyException();
        await().until(() -> before.containsAll(liveStreamThreads()));

        streams.start();
        open(1, "c");
    }

    private long validations() {
        return mockingDetails(authenticator).getInvocations().size();
    }

    private static Set<Thread> liveStreamThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(thread -> thread.getName().startsWith("notification-stream-"))
                .collect(Collectors.toSet());
    }

    private CountDownLatch latch() {
        CountDownLatch latch = new CountDownLatch(1);
        latches.add(latch);
        return latch;
    }

    private interface Hook {
        void run() throws IOException, InterruptedException;
    }

    /** 서블릿 없이 쓰기·완료 호출과 컨테이너 통지를 관찰한다. */
    private static final class FakeEmitter extends SseEmitter {
        final List<String> sent = new CopyOnWriteArrayList<>();
        final AtomicInteger completions = new AtomicInteger();
        volatile Hook beforeSend = () -> {};
        volatile Runnable completionCallback;
        volatile Runnable timeoutCallback;
        volatile java.util.function.Consumer<Throwable> errorCallback;

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            try {
                beforeSend.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            sent.add(builder.build().stream().map(d -> d.getData().toString()).collect(Collectors.joining()));
        }

        @Override
        public void complete() {
            completions.incrementAndGet();
        }

        @Override
        public void onCompletion(Runnable callback) {
            completionCallback = callback;
        }

        @Override
        public void onTimeout(Runnable callback) {
            timeoutCallback = callback;
        }

        @Override
        public void onError(java.util.function.Consumer<Throwable> callback) {
            errorCallback = callback;
        }
    }
}
