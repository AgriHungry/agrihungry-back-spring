package com.agrihungry.auth.mail;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 재설정 메일을 요청 스레드 밖에서 보낸다. A-10의 응답 내용·시간이 발송 대상 여부와 발송 성패에 좌우되지 않게 하기 위해서다. 대기열 거절과
 * {@link PasswordResetMailer.NotDeliveredException}은 전달되지 않은 것이 확실하므로 {@code onUndelivered}를 실행한다. 그 밖의 실패는 전달 여부를 모르므로 실행하지
 * 않는다. 예외 클래스명만 기록한다(메시지에는 주소·코드가 섞일 수 있다). 재시도·영속 대기열은 없다.
 */
@Slf4j
@Component
public class PasswordResetDispatcher {

    private static final int THREADS = 2;
    private static final int QUEUE_CAPACITY = 100;

    private final PasswordResetMailer mailer;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            THREADS,
            THREADS,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            Thread.ofPlatform().daemon().name("password-reset-mail-", 0).factory());

    public PasswordResetDispatcher(PasswordResetMailer mailer) {
        this.mailer = mailer;
    }

    public boolean isAvailable() {
        return mailer.isAvailable();
    }

    public void dispatch(String email, String code, Runnable onUndelivered) {
        try {
            executor.execute(() -> send(email, code, onUndelivered));
        } catch (RejectedExecutionException e) {
            log.error("password reset mail dropped. cause=queue-rejected");
            undelivered(onUndelivered);
        }
    }

    private void send(String email, String code, Runnable onUndelivered) {
        try {
            mailer.send(email, code);
        } catch (PasswordResetMailer.NotDeliveredException e) {
            log.error("password reset mail failed. cause=not-delivered");
            undelivered(onUndelivered);
        } catch (RuntimeException e) {
            log.error("password reset mail failed. cause={}", e.getClass().getSimpleName());
        }
    }

    private void undelivered(Runnable onUndelivered) {
        try {
            onUndelivered.run();
        } catch (RuntimeException e) {
            // 무효화하지 못한 코드는 5분 뒤 만료한다. A-10 응답은 바꾸지 않는다.
            log.error(
                    "password reset code revocation failed. cause={}",
                    e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
