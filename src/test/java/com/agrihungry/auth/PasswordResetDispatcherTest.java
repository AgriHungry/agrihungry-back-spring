package com.agrihungry.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.agrihungry.auth.mail.PasswordResetDispatcher;
import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PasswordResetDispatcherTest {

    @Test
    @DisplayName("대기열이 거절한 발급만 미전달 처리하며, 무효화가 실패해도 호출자에게 예외가 나가지 않는다")
    void queueRejection() {
        CountDownLatch release = new CountDownLatch(1);
        CapturingPasswordResetMailer mailer = new CapturingPasswordResetMailer();
        mailer.onSend(sent -> {
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        PasswordResetDispatcher dispatcher = new PasswordResetDispatcher(mailer);
        List<Integer> undelivered = new ArrayList<>();
        try {
            // 발송 스레드 2개 + 대기열 100개가 차고 그 뒤는 거절된다.
            for (int i = 0; i < 103; i++) {
                int issue = i;
                dispatcher.dispatch("a@example.com", "000000", () -> undelivered.add(issue));
            }
            assertThat(undelivered).containsExactly(102);
            assertThatCode(() -> dispatcher.dispatch("a@example.com", "000000", () -> {
                        throw new IllegalStateException("store down");
                    }))
                    .doesNotThrowAnyException();
        } finally {
            release.countDown();
            ReflectionTestUtils.invokeMethod(dispatcher, "shutdown");
        }
    }
}
