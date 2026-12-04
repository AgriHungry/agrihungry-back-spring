package com.agrihungry.auth.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.support.LocalSmtpReceiver;
import com.agrihungry.auth.support.LocalSmtpReceiver.Mode;
import com.agrihungry.auth.support.TestCertificate;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 발송 수단 선택과 기동 검증. 설정 값은 모두 합성이며 SMTP 연결은 만들지 않는다. */
class PasswordResetMailConfigTest {

    private static final String SECRET = "smtp-secret-" + UUID.randomUUID();

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PasswordResetMailConfig.class);

    @Test
    @DisplayName("기본(설정 없음)은 사용 불가 구현이다: A-10은 503으로 닫힌다")
    void disabledByDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PasswordResetMailer.class))
                    .isExactlyInstanceOf(UnconfiguredPasswordResetMailer.class);
            assertThat(context.getBean(PasswordResetMailer.class).isAvailable()).isFalse();
        });
    }

    @Test
    @DisplayName("값이 있어도 enabled가 아니면 SMTP 어댑터를 만들지 않는다")
    void valuesAloneDoNotEnable() {
        runner.withPropertyValues(complete(false))
                .run(context -> assertThat(context.getBean(PasswordResetMailer.class))
                        .isExactlyInstanceOf(UnconfiguredPasswordResetMailer.class));
    }

    @Test
    @DisplayName("켜고 값이 모두 있으면 SMTP 어댑터이며, 기동 중 SMTP에 접속하지 않는다")
    void enabled(@TempDir Path directory) throws Exception {
        TestCertificate certificate = TestCertificate.create(directory, "ip:127.0.0.1");
        try (LocalSmtpReceiver receiver = new LocalSmtpReceiver(Mode.STARTTLS, certificate, "u", SECRET)) {
            runner.withPropertyValues(complete(true))
                    .withPropertyValues("app.password-reset.mail.port=" + receiver.port())
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        PasswordResetMailer mailer = context.getBean(PasswordResetMailer.class);
                        assertThat(mailer).isExactlyInstanceOf(SmtpPasswordResetMailer.class);
                        assertThat(mailer.isAvailable()).isTrue();
                    });
            assertThat(receiver.connections()).isZero();
        }
    }

    @Test
    @DisplayName("켰는데 값이 빠지면 기동을 거부하고, 오류에는 키 이름만 있고 비밀 값은 없다")
    void incompleteFailsStartup() {
        runner.withPropertyValues("app.password-reset.mail.enabled=true", "app.password-reset.mail.password=" + SECRET)
                .run(context -> {
                    assertThat(context).hasFailed();
                    String message = rootMessage(context.getStartupFailure());
                    assertThat(message).contains("host", "username", "from").doesNotContain(SECRET);
                });
    }

    @Test
    @DisplayName("평문 모드는 선택할 수 없다")
    void plaintextIsNotAnOption() {
        runner.withPropertyValues(complete(true))
                .withPropertyValues("app.password-reset.mail.security=none")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("발신 주소는 표시 이름 없는 주소 하나여야 하고, 제한시간은 0보다 크고 60초 이하여야 한다")
    void rejectsBadFromAndTimeouts() {
        for (String bad : new String[] {
            "app.password-reset.mail.from=not-an-address",
            "app.password-reset.mail.from=a@agrihungry.test, b@agrihungry.test",
            "app.password-reset.mail.from=Team <team@agrihungry.test>",
            "app.password-reset.mail.connect-timeout=0s",
            "app.password-reset.mail.read-timeout=61s",
            "app.password-reset.mail.write-timeout=-1s",
            "app.password-reset.mail.port=0"
        }) {
            runner.withPropertyValues(complete(true))
                    .withPropertyValues(bad)
                    .run(context -> assertThat(context).as(bad).hasFailed());
        }
    }

    @Test
    @DisplayName("제한시간이 1ms 미만이면(밀리초로 바꾸면 0 = 무한 대기) 기동을 거부한다")
    void rejectsSubMillisecondTimeouts() {
        for (String bad : new String[] {
            "app.password-reset.mail.connect-timeout=1ns",
            "app.password-reset.mail.read-timeout=999us",
            "app.password-reset.mail.write-timeout=999999ns",
            "app.password-reset.mail.connect-timeout=60001ms"
        }) {
            runner.withPropertyValues(complete(true)).withPropertyValues(bad).run(context -> {
                assertThat(context).as(bad).hasFailed();
                assertThat(rootMessage(context.getStartupFailure()))
                        .as(bad)
                        .contains(bad.substring("app.password-reset.mail.".length(), bad.indexOf('=')))
                        .doesNotContain(SECRET);
            });
        }
    }

    @Test
    @DisplayName("제한시간 경계: 1ms와 60s는 허용하고, 그 바로 바깥(1ms-1ns, 60s+1ns)은 거부한다")
    void timeoutBoundaries() {
        // 검증하려는 함정: 1ms 미만의 양수는 Jakarta Mail에 넘기는 밀리초 값이 0(무한 대기)이 된다.
        assertThat(Duration.ofNanos(1).toMillis()).isZero();
        assertThat(Duration.ofMillis(1).minusNanos(1).toMillis()).isZero();
        assertThat(withTimeout(Duration.ofMillis(1)).requireComplete()).isNotNull();
        assertThat(withTimeout(Duration.ofSeconds(60)).requireComplete()).isNotNull();
        for (Duration bad : new Duration[] {
            Duration.ofNanos(1),
            Duration.ofMillis(1).minusNanos(1),
            Duration.ofSeconds(60).plusNanos(1),
            Duration.ZERO,
            Duration.ofMillis(-1)
        }) {
            assertThatThrownBy(() -> withTimeout(bad).requireComplete())
                    .as(bad.toString())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("connect-timeout")
                    .hasMessageContaining("read-timeout")
                    .hasMessageContaining("write-timeout")
                    .hasMessageNotContaining(SECRET);
        }
    }

    @Test
    @DisplayName("설정 객체의 문자열 표현에는 비밀 값·주소가 없다")
    void toStringHidesSecrets() {
        PasswordResetMailProperties properties =
                SmtpPasswordResetMailerTest.properties(PasswordResetMailProperties.Security.STARTTLS, 587, null);
        assertThat(properties.toString())
                .doesNotContain(properties.password(), properties.username(), "agrihungry.test");
    }

    private static PasswordResetMailProperties withTimeout(Duration timeout) {
        return new PasswordResetMailProperties(
                true,
                "127.0.0.1",
                587,
                PasswordResetMailProperties.Security.STARTTLS,
                "u",
                SECRET,
                "no-reply@agrihungry.test",
                timeout,
                timeout,
                timeout);
    }

    private static String[] complete(boolean enabled) {
        return new String[] {
            "app.password-reset.mail.enabled=" + enabled,
            "app.password-reset.mail.host=127.0.0.1",
            "app.password-reset.mail.username=u",
            "app.password-reset.mail.password=" + SECRET,
            "app.password-reset.mail.from=no-reply@agrihungry.test"
        };
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        StringBuilder messages = new StringBuilder();
        while (current != null) {
            messages.append(current.getMessage()).append('\n');
            current = current.getCause();
        }
        return messages.toString();
    }
}
