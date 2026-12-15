package com.agrihungry.auth.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.mail.PasswordResetMailProperties.Security;
import com.agrihungry.auth.mail.PasswordResetMailer.NotDeliveredException;
import com.agrihungry.auth.mail.SmtpPasswordResetMailer.DeliveryOutcomeUnknownException;
import com.agrihungry.auth.support.LocalSmtpReceiver;
import com.agrihungry.auth.support.LocalSmtpReceiver.Fault;
import com.agrihungry.auth.support.LocalSmtpReceiver.Mode;
import com.agrihungry.auth.support.LocalSmtpReceiver.Received;
import com.agrihungry.auth.support.TestCertificate;
import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLSocketFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * SMTP 어댑터를 테스트가 직접 띄운 루프백 수신기({@link LocalSmtpReceiver})로만 검증한다. 주소는 예약 도메인({@code .invalid}·{@code .test})의 합성 값이고
 * 자격 증명·코드는 실행마다 만든다. 외부로 나가는 연결은 없다.
 */
@ExtendWith(OutputCaptureExtension.class)
class SmtpPasswordResetMailerTest {

    private static final String FROM = "no-reply@agrihungry.test";
    private static final String RECIPIENT = "member-" + UUID.randomUUID() + "@example.invalid";
    private static final String USERNAME = "smtp-user-" + UUID.randomUUID();
    private static final String PASSWORD = "smtp-secret-" + UUID.randomUUID();
    private static final String CODE = "%06d".formatted(new java.security.SecureRandom().nextInt(1_000_000));

    @TempDir
    static Path certificates;

    private static TestCertificate loopback;
    private static TestCertificate otherName;

    private LocalSmtpReceiver receiver;

    @BeforeAll
    static void certificates() {
        loopback = TestCertificate.create(certificates, "ip:127.0.0.1");
        otherName = TestCertificate.create(certificates, "dns:other-host.invalid");
    }

    @AfterEach
    void stop() throws Exception {
        if (receiver != null) {
            receiver.close();
        }
    }

    @Test
    @DisplayName("STARTTLS: TLS로 바꾼 뒤에만 인증하고, 팀 발신 주소에서 합성 수신자에게 코드가 담긴 메일 한 통을 보낸다")
    void startTlsDelivers(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);

        mailer(Security.STARTTLS, loopback.clientSocketFactory()).send(RECIPIENT, CODE);

        Received mail = receiver.await(5000);
        assertThat(mail).isNotNull();
        assertThat(mail.envelopeFrom()).isEqualTo(FROM);
        assertThat(mail.recipients()).containsExactly(RECIPIENT);
        assertThat(mail.authUser()).isEqualTo(USERNAME);
        assertThat(receiver.events()).containsSubsequence("STARTTLS", "TLS", "AUTH", "MAIL", "RCPT", "DATA");
        assertThat(receiver.events()).doesNotContain("AUTH-PLAINTEXT");

        MimeMessage message = parse(mail);
        assertThat(message.getSubject())
                .isEqualTo(SmtpPasswordResetMailer.SUBJECT)
                .doesNotContain(CODE);
        assertThat(((InternetAddress) message.getFrom()[0]).getAddress()).isEqualTo(FROM);
        assertThat(message.getAllRecipients())
                .extracting(a -> ((InternetAddress) a).getAddress())
                .containsExactly(RECIPIENT);
        String body = (String) message.getContent();
        assertThat(body).containsPattern("(?m)^" + CODE + "\\r?$").contains("5분");
        assertThat(message.getHeader("Message-ID")[0]).contains("agrihungry.test");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("A-13 가입 확인 메일: 같은 TLS·인증 경로로 보내되 제목·본문은 가입 전용이며 재설정 문구가 없다")
    void signupCodeUsesSignupCopy(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);

        mailer(Security.STARTTLS, loopback.clientSocketFactory()).sendSocialSignupCode(RECIPIENT, CODE);

        Received mail = receiver.await(5000);
        assertThat(mail).isNotNull();
        assertThat(mail.recipients()).containsExactly(RECIPIENT);
        assertThat(mail.authUser()).isEqualTo(USERNAME);
        assertThat(receiver.events()).containsSubsequence("STARTTLS", "TLS", "AUTH", "MAIL", "RCPT", "DATA");
        MimeMessage message = parse(mail);
        assertThat(message.getSubject())
                .isEqualTo(SmtpPasswordResetMailer.SIGNUP_SUBJECT)
                .isNotEqualTo(SmtpPasswordResetMailer.SUBJECT)
                .doesNotContain(CODE, "비밀번호");
        String body = (String) message.getContent();
        assertThat(body)
                .containsPattern("(?m)^" + CODE + "\\r?$")
                .contains("회원가입", "5분")
                .doesNotContain("비밀번호", "재설정");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("알림 메일(구독 결제 안내): 같은 TLS·인증 경로로 부르는 쪽의 제목·본문을 그대로 보낸다")
    void noticeUsesCallerCopy(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);

        mailer(Security.STARTTLS, loopback.clientSocketFactory())
                .sendNotice(
                        RECIPIENT,
                        "[AgriHungry] agrimate 플러스 정기 결제에 실패했습니다",
                        "결제 카드: 끝자리 789*\n다시 결제하는 때: 2027년 1월 12일 10:00\n");

        Received mail = receiver.await(5000);
        assertThat(mail).isNotNull();
        assertThat(mail.recipients()).containsExactly(RECIPIENT);
        assertThat(receiver.events()).containsSubsequence("STARTTLS", "TLS", "AUTH", "MAIL", "RCPT", "DATA");
        MimeMessage message = parse(mail);
        assertThat(message.getSubject()).isEqualTo("[AgriHungry] agrimate 플러스 정기 결제에 실패했습니다");
        assertThat((String) message.getContent()).contains("끝자리 789*", "2027년 1월 12일 10:00");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("SSL(암묵적 TLS): 처음부터 TLS로 연결해 발송한다")
    void implicitTlsDelivers(CapturedOutput output) throws Exception {
        receiver = start(Mode.IMPLICIT_TLS, loopback);

        mailer(Security.SSL, loopback.clientSocketFactory()).send(RECIPIENT, CODE);

        Received mail = receiver.await(5000);
        assertThat(mail).isNotNull();
        assertThat(mail.authUser()).isEqualTo(USERNAME);
        assertThat(receiver.events()).doesNotContain("STARTTLS", "AUTH-PLAINTEXT");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("STARTTLS를 광고하지 않는 서버: 평문으로 인증·발송하지 않고 미전달로 끝난다")
    void refusesPlaintext(CapturedOutput output) throws Exception {
        receiver = start(Mode.PLAINTEXT_ONLY, loopback);

        assertThatThrownBy(() -> mailer(Security.STARTTLS, loopback.clientSocketFactory())
                        .send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class)
                .hasNoCause();

        assertThat(receiver.events()).doesNotContain("AUTH-PLAINTEXT", "AUTH", "MAIL");
        assertThat(receiver.await(200)).isNull();
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("신뢰할 수 없는 인증서(JVM 기본 신뢰 저장소): 인증 전에 끊고 미전달")
    void rejectsUntrustedCertificate(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);

        assertThatThrownBy(() -> mailer(Security.STARTTLS, null).send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(receiver.events()).doesNotContain("TLS", "AUTH", "AUTH-PLAINTEXT", "MAIL");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("신뢰하는 인증서라도 서버 이름이 다르면 인증 전에 끊고 미전달")
    void rejectsHostnameMismatch(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, otherName);

        assertThatThrownBy(() -> mailer(Security.STARTTLS, otherName.clientSocketFactory())
                        .send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(receiver.events()).doesNotContain("AUTH", "AUTH-PLAINTEXT", "MAIL");
        assertSecretsAbsent(output);
    }

    @Test
    // implicitTlsDelivers와 다른 점은 인증서 SAN뿐이다(같은 신뢰 팩터리). Angus는 이 경우 원인을 경로 검증 예외로 보고한다.
    @DisplayName("SSL 모드도 서버 이름을 확인한다")
    void implicitTlsChecksHostname() throws Exception {
        receiver = start(Mode.IMPLICIT_TLS, otherName);

        assertThatThrownBy(() ->
                        mailer(Security.SSL, otherName.clientSocketFactory()).send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(receiver.events()).doesNotContain("AUTH", "MAIL");
    }

    @Test
    @DisplayName("인증 실패(535): 메시지를 넘기지 않았으므로 미전달")
    void authenticationFailure(CapturedOutput output) throws Exception {
        receiver = new LocalSmtpReceiver(Mode.STARTTLS, loopback, USERNAME, "different-" + UUID.randomUUID());

        assertThatThrownBy(() -> mailer(Security.STARTTLS, loopback.clientSocketFactory())
                        .send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(receiver.events()).contains("AUTH-REJECTED").doesNotContain("MAIL");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("TLS 뒤 쓸 수 있는 AUTH가 없는 릴레이: 인증 없이 MAIL·DATA를 보내지 않고 연결을 닫으며 미전달")
    void refusesUnauthenticatedRelay(CapturedOutput output) throws Exception {
        for (Mode mode : new Mode[] {Mode.STARTTLS, Mode.IMPLICIT_TLS}) {
            for (Fault fault : new Fault[] {Fault.NO_AUTH_ADVERTISED, Fault.UNUSABLE_AUTH_MECHANISM}) {
                try (LocalSmtpReceiver relay = start(mode, loopback)) {
                    relay.fault(fault);
                    Security security = mode == Mode.STARTTLS ? Security.STARTTLS : Security.SSL;
                    AtomicReference<Transport> opened = new AtomicReference<>();
                    SmtpPasswordResetMailer mailer =
                            capturing(properties(security, relay.port(), Duration.ofSeconds(5)), opened);

                    assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE))
                            .as("%s %s", mode, fault)
                            .isExactlyInstanceOf(NotDeliveredException.class)
                            .hasNoCause();

                    assertThat(opened.get().isConnected()).isFalse();
                    assertThat(relay.await(200)).isNull();
                    assertThat(relay.events()).doesNotContain("AUTH", "AUTH-PLAINTEXT", "MAIL", "RCPT", "DATA");
                }
            }
        }
        assertThat(output.getAll()).contains("stage=connect", "cause=AuthenticationFailedException");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("MAIL 451·RCPT 550·DATA 554 거절: 서버가 받지 않았으므로 미전달이며 응답 코드만 기록한다")
    void serverRejections(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);
        SmtpPasswordResetMailer mailer = mailer(Security.STARTTLS, loopback.clientSocketFactory());

        for (Fault fault : new Fault[] {Fault.REJECT_MAIL, Fault.REJECT_RCPT, Fault.REJECT_DATA}) {
            receiver.fault(fault);
            assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE))
                    .as(fault.name())
                    .isExactlyInstanceOf(NotDeliveredException.class);
        }

        assertThat(output.getAll()).contains("reply=451", "reply=550", "reply=554");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("본문 전송 뒤 연결이 끊기면 서버가 받았는지 모르므로 결과 불명(코드를 무효화하지 않는 예외)")
    void disconnectAfterDataIsUnknown(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);
        receiver.fault(Fault.DROP_AFTER_DATA);

        assertThatThrownBy(() -> mailer(Security.STARTTLS, loopback.clientSocketFactory())
                        .send(RECIPIENT, CODE))
                .isExactlyInstanceOf(DeliveryOutcomeUnknownException.class)
                .isNotInstanceOf(NotDeliveredException.class)
                .hasNoCause();

        assertThat(receiver.await(1000)).isNotNull();
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("본문 전송 뒤 응답이 없으면 읽기 제한시간 안에 결과 불명으로 끝난다")
    void stallAfterDataTimesOut(CapturedOutput output) throws Exception {
        receiver = start(Mode.STARTTLS, loopback);
        receiver.fault(Fault.STALL_AFTER_DATA);
        SmtpPasswordResetMailer mailer =
                mailer(Security.STARTTLS, loopback.clientSocketFactory(), Duration.ofSeconds(1));

        long started = System.nanoTime();
        assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE))
                .isExactlyInstanceOf(DeliveryOutcomeUnknownException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("인사말이 오지 않는 서버: 읽기 제한시간 안에 미전달로 끝난다")
    void silentServerTimesOut() throws Exception {
        receiver = start(Mode.STARTTLS, loopback);
        receiver.fault(Fault.SILENT_GREETING);
        SmtpPasswordResetMailer mailer =
                mailer(Security.STARTTLS, loopback.clientSocketFactory(), Duration.ofSeconds(1));

        long started = System.nanoTime();
        assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE)).isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("연결 거부(닫힌 로컬 포트): 미전달")
    void connectionRefused() throws Exception {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = probe.getLocalPort();
        }
        SmtpPasswordResetMailer mailer = new SmtpPasswordResetMailer(
                properties(Security.STARTTLS, closedPort, Duration.ofSeconds(2)), loopback.clientSocketFactory());

        assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE)).isExactlyInstanceOf(NotDeliveredException.class);
    }

    @Test
    @DisplayName("수신 주소 형식 오류는 서버에 연결하지 않고 미전달")
    void malformedRecipient() throws Exception {
        receiver = start(Mode.STARTTLS, loopback);

        assertThatThrownBy(() -> mailer(Security.STARTTLS, loopback.clientSocketFactory())
                        .send("not an address", CODE))
                .isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(receiver.connections()).isZero();
    }

    @Test
    @DisplayName("한 인스턴스로 여러 번 보낼 수 있다(발송마다 새 연결)")
    void reusable() throws Exception {
        receiver = start(Mode.STARTTLS, loopback);
        SmtpPasswordResetMailer mailer = mailer(Security.STARTTLS, loopback.clientSocketFactory());

        mailer.send(RECIPIENT, CODE);
        mailer.send(RECIPIENT, CODE);

        assertThat(receiver.await(5000)).isNotNull();
        assertThat(receiver.await(5000)).isNotNull();
        assertThat(receiver.connections()).isEqualTo(2);
    }

    @Test
    @DisplayName("전송 객체를 얻은 뒤 connect가 실패하면 그 전송 객체를 닫고, 미전달로 분류하며 비밀 값을 노출하지 않는다")
    void connectFailureClosesTransport(CapturedOutput output) {
        RecordingTransport transport = new RecordingTransport(
                new AuthenticationFailedException("535 rejected " + USERNAME + " " + PASSWORD + " " + RECIPIENT), null);
        SmtpPasswordResetMailer mailer = withTransport(transport);

        assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE))
                .isExactlyInstanceOf(NotDeliveredException.class)
                .hasNoCause();

        assertThat(transport.connectAttempts.get()).isEqualTo(1);
        assertThat(transport.closeCalls.get()).isEqualTo(1);
        assertThat(transport.sendCalls.get()).isZero();
        assertThat(output.getAll())
                .contains("stage=connect", "cause=AuthenticationFailedException")
                .doesNotContain("535 rejected");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("connect 실패 뒤 닫기까지 실패해도(검사·비검사 예외) 미전달 분류는 그대로이고 비밀 값을 노출하지 않는다")
    void connectFailureSurvivesCloseFailure(CapturedOutput output) {
        for (RuntimeException unchecked :
                new RuntimeException[] {null, new IllegalStateException("close " + PASSWORD)}) {
            RecordingTransport transport = new RecordingTransport(
                    new MessagingException("connect refused " + PASSWORD),
                    unchecked == null ? new MessagingException("quit failed " + RECIPIENT) : null);
            transport.uncheckedOnClose = unchecked;
            SmtpPasswordResetMailer mailer = withTransport(transport);

            assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE))
                    .isExactlyInstanceOf(NotDeliveredException.class)
                    .hasNoCause()
                    .hasNoSuppressedExceptions();
            assertThat(transport.closeCalls.get()).isEqualTo(1);
        }

        assertThat(output.getAll()).contains("stage=connect", "close failed");
        assertSecretsAbsent(output);
    }

    @Test
    @DisplayName("실제 SMTP 전송 객체로 인증이 실패해도(535) 같은 전송 객체를 닫고 연결 상태로 남기지 않는다")
    void realTransportClosedAfterAuthenticationFailure(CapturedOutput output) throws Exception {
        receiver = new LocalSmtpReceiver(Mode.STARTTLS, loopback, USERNAME, "different-" + UUID.randomUUID());
        AtomicReference<Transport> opened = new AtomicReference<>();
        SmtpPasswordResetMailer mailer =
                capturing(properties(Security.STARTTLS, receiver.port(), Duration.ofSeconds(5)), opened);

        assertThatThrownBy(() -> mailer.send(RECIPIENT, CODE)).isExactlyInstanceOf(NotDeliveredException.class);

        assertThat(opened.get()).isNotNull();
        assertThat(opened.get().isConnected()).isFalse();
        assertThat(receiver.events()).contains("AUTH-REJECTED").doesNotContain("MAIL");
        assertSecretsAbsent(output);
    }

    /** 실제 SMTP 전송 객체를 그대로 쓰되, 발송 뒤 상태를 확인할 수 있게 붙잡아 둔다. */
    private static SmtpPasswordResetMailer capturing(
            PasswordResetMailProperties properties, AtomicReference<Transport> opened) {
        return new SmtpPasswordResetMailer(properties, loopback.clientSocketFactory()) {
            @Override
            Transport openTransport() throws MessagingException {
                Transport transport = super.openTransport();
                opened.set(transport);
                return transport;
            }
        };
    }

    private SmtpPasswordResetMailer withTransport(Transport transport) {
        return new SmtpPasswordResetMailer(
                properties(Security.STARTTLS, 2525, Duration.ofSeconds(1)), loopback.clientSocketFactory()) {
            @Override
            Transport openTransport() {
                return transport;
            }
        };
    }

    /** 네트워크 없이 connect 실패·close 호출을 기록하는 전송 객체. 예외 메시지에 비밀 값을 넣어 노출 여부를 함께 본다. */
    private static final class RecordingTransport extends Transport {

        final AtomicInteger connectAttempts = new AtomicInteger();
        final AtomicInteger closeCalls = new AtomicInteger();
        final AtomicInteger sendCalls = new AtomicInteger();
        private final MessagingException onConnect;
        private final MessagingException onClose;
        RuntimeException uncheckedOnClose;

        RecordingTransport(MessagingException onConnect, MessagingException onClose) {
            super(Session.getInstance(new Properties()), null);
            this.onConnect = onConnect;
            this.onClose = onClose;
        }

        @Override
        protected boolean protocolConnect(String host, int port, String user, String password)
                throws MessagingException {
            connectAttempts.incrementAndGet();
            throw onConnect;
        }

        @Override
        public synchronized void close() throws MessagingException {
            closeCalls.incrementAndGet();
            if (uncheckedOnClose != null) {
                throw uncheckedOnClose;
            }
            if (onClose != null) {
                throw onClose;
            }
        }

        @Override
        public void sendMessage(Message message, Address[] addresses) {
            sendCalls.incrementAndGet();
        }
    }

    private LocalSmtpReceiver start(Mode mode, TestCertificate certificate) throws Exception {
        return new LocalSmtpReceiver(mode, certificate, USERNAME, PASSWORD);
    }

    private SmtpPasswordResetMailer mailer(Security security, SSLSocketFactory factory) {
        return mailer(security, factory, Duration.ofSeconds(5));
    }

    private SmtpPasswordResetMailer mailer(Security security, SSLSocketFactory factory, Duration timeout) {
        return new SmtpPasswordResetMailer(properties(security, receiver.port(), timeout), factory);
    }

    static PasswordResetMailProperties properties(Security security, int port, Duration timeout) {
        return new PasswordResetMailProperties(
                true, "127.0.0.1", port, security, USERNAME, PASSWORD, FROM, timeout, timeout, timeout);
    }

    private static MimeMessage parse(Received mail) throws Exception {
        return new MimeMessage(
                Session.getInstance(new Properties()),
                new ByteArrayInputStream(mail.data().getBytes(StandardCharsets.ISO_8859_1)));
    }

    private static void assertSecretsAbsent(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(RECIPIENT, PASSWORD, USERNAME)
                .doesNotContainPattern("\\b" + CODE + "\\b");
    }
}
