package com.agrihungry.auth.mail;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 인증 코드 메일(A-10 재설정, A-13 소셜 가입 확인)을 요청 스레드 밖에서 보낸다. A-10의 응답 내용·시간이 발송 대상 여부와 발송 성패에 좌우되지 않게 하기 위해서다. 대기열 거절과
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
        submit("password reset", () -> mailer.send(email, code), onUndelivered);
    }

    /** A-13 가입 확인 코드. 재설정과 같은 발송 스레드·대기열·실패 분류를 쓰고 문구만 다르다. */
    public void dispatchSocialSignup(String email, String code, Runnable onUndelivered) {
        submit("social signup", () -> mailer.sendSocialSignupCode(email, code), onUndelivered);
    }

    /** M-18 탈퇴 본인 확인 코드. 같은 발송 스레드·대기열·실패 분류를 쓰고 문구만 다르다. */
    public void dispatchWithdrawal(String email, String code, Runnable onUndelivered) {
        submit("withdrawal reauth", () -> mailer.sendWithdrawalCode(email, code), onUndelivered);
    }

    private void submit(String purpose, Runnable sendMail, Runnable onUndelivered) {
        try {
            executor.execute(() -> send(purpose, sendMail, onUndelivered));
        } catch (RejectedExecutionException e) {
            log.error("{} mail dropped. cause=queue-rejected", purpose);
            undelivered(purpose, onUndelivered);
        }
    }

    private void send(String purpose, Runnable sendMail, Runnable onUndelivered) {
        try {
            sendMail.run();
        } catch (PasswordResetMailer.NotDeliveredException e) {
            log.error("{} mail failed. cause=not-delivered", purpose);
            undelivered(purpose, onUndelivered);
        } catch (RuntimeException e) {
            log.error("{} mail failed. cause={}", purpose, e.getClass().getSimpleName());
        }
    }

    private void undelivered(String purpose, Runnable onUndelivered) {
        try {
            onUndelivered.run();
        } catch (RuntimeException e) {
            // 무효화하지 못한 코드는 5분 뒤 만료한다. 이미 보낸 202 응답은 바꾸지 않는다.
            log.error(
                    "{} code revocation failed. cause={}", purpose, e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
