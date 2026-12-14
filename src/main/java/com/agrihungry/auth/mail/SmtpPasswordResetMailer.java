package com.agrihungry.auth.mail;

import com.agrihungry.auth.session.PasswordResetStore;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.session.WithdrawalReauthStore;
import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Properties;
import javax.net.ssl.SSLSocketFactory;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;

/**
 * SMTP로 재설정 코드를 보낸다(SCRUM-26). {@link PasswordResetMailConfig}가 {@code app.password-reset.mail.enabled=true}일 때만 만든다.
 *
 * <p>보안: 평문 전송은 없다. STARTTLS 모드는 서버가 STARTTLS를 지원하지 않으면 인증 전에 끊고, 두 모드 모두 인증서와 서버 이름을 확인한다(신뢰 저장소는 JVM
 * 기본). 인증 없는 발송은 없다: 서버가 AUTH를 광고하고 인증이 성공하지 않으면 MAIL 전에 끊는다. TCP 연결과 개별 읽기·쓰기에 제한시간을 두며, 발송 전체의 시간 상한은 아니다.
 * Jakarta Mail 디버그 출력(인증 정보가 찍힌다)은 끈다.
 *
 * <p>실패 분류({@link PasswordResetMailer} 계약):
 *
 * <ul>
 *   <li>메시지 전송 명령 전의 실패(수신 주소 형식, 연결·TLS·인증 실패, 그 단계의 제한시간)는 메시지를 넘기지 않았으므로 {@link NotDeliveredException}.
 *   <li>서버가 MAIL·RCPT·DATA에 거절 응답(4xx·5xx)을 준 경우도 수락되지 않았으므로 {@link NotDeliveredException}.
 *   <li>전송 중 입출력 오류·제한시간처럼 서버가 받았는지 알 수 없으면 {@link DeliveryOutcomeUnknownException}. 코드는 남고 기존 만료(5분)를 따른다.
 * </ul>
 *
 * 로그에는 단계·예외 클래스명·SMTP 응답 코드만 남긴다. 예외 메시지에는 주소·서버 응답 원문이 섞일 수 있어 기록하거나 전파하지 않는다.
 */
@Slf4j
public class SmtpPasswordResetMailer implements PasswordResetMailer {

    static final String SUBJECT = "[AgriHungry] 비밀번호 재설정 코드";
    static final String SIGNUP_SUBJECT = "[AgriHungry] 회원가입 이메일 인증 코드";

    /** 로그의 용도 표시. 주소·코드는 넣지 않는다. */
    private static final String RESET_LOG = "password reset mail";

    private static final String SIGNUP_LOG = "social signup mail";

    static final String WITHDRAWAL_SUBJECT = "[AgriHungry] 회원 탈퇴 본인 확인 코드";

    private static final String WITHDRAWAL_LOG = "withdrawal reauth mail";

    private static final String NOTICE_LOG = "notice mail";

    /** SMTP AUTH 성공 응답 코드(RFC 4954). */
    private static final int AUTH_SUCCEEDED = 235;

    private final PasswordResetMailProperties properties;
    private final Session session;
    private final InternetAddress from;

    public SmtpPasswordResetMailer(PasswordResetMailProperties properties) {
        this(properties, null);
    }

    /**
     * @param tlsSocketFactory 테스트 전용: 테스트가 만든 인증서를 신뢰하는 TLS 소켓 팩터리. {@code null}이면 JVM 기본 신뢰 저장소를 쓴다. 서버 이름 확인은
     *     어느 쪽이든 켜져 있다.
     */
    SmtpPasswordResetMailer(PasswordResetMailProperties properties, SSLSocketFactory tlsSocketFactory) {
        this.properties = properties.requireComplete();
        try {
            this.from = new InternetAddress(properties.from().trim(), true);
        } catch (AddressException e) {
            throw new IllegalStateException("app.password-reset.mail.from이 잘못되었습니다.");
        }
        this.session = Session.getInstance(sessionProperties(properties, from, tlsSocketFactory));
        this.session.setDebug(false);
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public void send(String email, String code) {
        deliver(RESET_LOG, email, SUBJECT, body(code));
    }

    /** 가입 전용 제목·본문. 재설정 문구를 쓰지 않는다. 전송·실패 분류는 재설정 메일과 같다. */
    @Override
    public void sendSocialSignupCode(String email, String code) {
        deliver(SIGNUP_LOG, email, SIGNUP_SUBJECT, signupBody(code));
    }

    /** 탈퇴 전용 제목·본문. 전송·실패 분류는 재설정 메일과 같다. */
    @Override
    public void sendWithdrawalCode(String email, String code) {
        deliver(WITHDRAWAL_LOG, email, WITHDRAWAL_SUBJECT, withdrawalBody(code));
    }

    /** 코드가 없는 알림. 제목·본문은 부르는 쪽이 정한다. 전송·실패 분류는 코드 메일과 같다. */
    @Override
    public void sendNotice(String email, String subject, String text) {
        deliver(NOTICE_LOG, email, subject, text);
    }

    private void deliver(String purpose, String email, String subject, String text) {
        MimeMessage message;
        InternetAddress recipient;
        try {
            recipient = new InternetAddress(email, true);
            message = message(recipient, subject, text);
        } catch (MessagingException e) {
            throw notDelivered(purpose, "compose", e);
        }
        Transport transport;
        try {
            transport = openTransport();
        } catch (MessagingException e) {
            throw notDelivered(purpose, "connect", e);
        }
        boolean ready = false;
        try {
            transport.connect(properties.host(), properties.port(), properties.username(), properties.password());
            requireAuthenticated(transport);
            ready = true;
        } catch (MessagingException e) {
            throw notDelivered(purpose, "connect", e);
        } finally {
            // 연결·TLS·인증 도중 실패해도 열렸을 수 있는 소켓을 닫는다. 결과(미전달)는 닫기 성패와 무관하다.
            if (!ready) {
                closeQuietly(purpose, transport);
            }
        }
        try {
            transport.sendMessage(message, new Address[] {recipient});
        } catch (SendFailedException e) {
            // MAIL·RCPT·DATA 거절. 서버의 4xx·5xx 응답이 있을 때만 수락되지 않은 것이 확실하다. 연결이 끊겨 응답을 못 읽은 경우에도 이 예외가 올 수
            // 있으므로(응답 코드 -1) 그때는 결과 불명이다. 수신자가 하나이므로 일부만 보내진 경우는 없다.
            int reply = replyCode(e);
            boolean sentToSome = e.getValidSentAddresses() != null && e.getValidSentAddresses().length > 0;
            if (reply >= 400 && reply <= 599 && !sentToSome) {
                throw notDelivered(purpose, "send", e);
            }
            throw outcomeUnknown(purpose, "send", e);
        } catch (MessagingException e) {
            throw outcomeUnknown(purpose, "send", e);
        } finally {
            closeQuietly(purpose, transport);
        }
    }

    /** 발송마다 새 전송 객체를 얻는다. 테스트가 연결 실패 뒤 정리를 확인하려고 바꿔 끼우는 지점이다. */
    Transport openTransport() throws MessagingException {
        return session.getTransport("smtp");
    }

    /**
     * Angus는 {@code mail.smtp.auth=true}여도 서버가 EHLO에 AUTH를 광고하지 않으면 인증을 건너뛰고 연결 성공으로 끝낸다. 그래서 메시지를 넘기기 전에 AUTH 광고와, 연결
     * 단계의 마지막 응답이 인증 성공(235)인지를 함께 확인한다. 광고된 방식을 쓸 수 없거나 인증이 거절되면 {@code connect}가 이미 실패한다.
     */
    private static void requireAuthenticated(Transport transport) throws AuthenticationFailedException {
        if (!(transport instanceof SMTPTransport smtp
                && (smtp.supportsExtension("AUTH") || smtp.supportsExtension("AUTH=LOGIN"))
                && smtp.getLastReturnCode() == AUTH_SUCCEEDED)) {
            throw new AuthenticationFailedException("SMTP authentication did not take place");
        }
    }

    private MimeMessage message(InternetAddress recipient, String subject, String text) throws MessagingException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(from);
        message.setRecipient(Message.RecipientType.TO, recipient);
        message.setSubject(subject, StandardCharsets.UTF_8.name());
        message.setSentDate(new Date());
        message.setText(text, StandardCharsets.UTF_8.name());
        message.saveChanges();
        return message;
    }

    static String signupBody(String code) {
        return """
                AgriHungry 소셜 회원가입 이메일 인증 코드입니다.

                %s

                가입 화면에 이 코드를 입력하면 이메일 인증이 완료됩니다.
                이 코드는 최대 %d분 동안 유효하며 한 번만 사용할 수 있습니다.
                가입 진행 시간(%d분)이 먼저 끝나면 코드도 함께 만료되니, 그때는 소셜 로그인부터 다시 해 주세요.
                가입을 요청하지 않았다면 이 메일을 무시하세요. 계정은 만들어지지 않습니다.
                """.formatted(
                code, SocialSignupProofStore.CODE_TTL.toMinutes(), SocialSignupProofStore.PROOF_TTL.toMinutes());
    }

    static String withdrawalBody(String code) {
        return """
                AgriHungry 회원 탈퇴 본인 확인 코드입니다.

                %s

                탈퇴 화면에 이 코드를 입력하면 본인 확인이 완료됩니다.
                이 코드는 최대 %d분 동안 유효하며 한 번만 사용할 수 있습니다.
                탈퇴를 요청하지 않았다면 이 코드를 누구에게도 알려 주지 말고 비밀번호와 소셜 계정 보안을 확인해 주세요.
                """.formatted(code, WithdrawalReauthStore.CODE_TTL.toMinutes());
    }

    static String body(String code) {
        return """
                AgriHungry 비밀번호 재설정 코드입니다.

                %s

                이 코드는 %d분 동안 유효하며 한 번만 사용할 수 있습니다.
                요청하지 않았다면 이 메일을 무시하세요. 비밀번호는 바뀌지 않습니다.
                """.formatted(code, PasswordResetStore.CODE_TTL.toMinutes());
    }

    private static Properties sessionProperties(
            PasswordResetMailProperties properties, InternetAddress from, SSLSocketFactory tlsSocketFactory) {
        Properties props = new Properties();
        props.put("mail.debug", "false");
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.from", from.getAddress());
        props.put("mail.smtp.from", from.getAddress());
        props.put("mail.smtp.host", properties.host());
        props.put("mail.smtp.port", Integer.toString(properties.port()));
        props.put("mail.smtp.auth", "true");
        props.put(
                "mail.smtp.connectiontimeout",
                Long.toString(properties.connectTimeout().toMillis()));
        props.put("mail.smtp.timeout", Long.toString(properties.readTimeout().toMillis()));
        props.put(
                "mail.smtp.writetimeout",
                Long.toString(properties.writeTimeout().toMillis()));
        props.put("mail.smtp.ssl.checkserveridentity", "true");
        props.put("mail.smtp.ssl.protocols", "TLSv1.3 TLSv1.2");
        switch (properties.security()) {
            case STARTTLS -> {
                props.put("mail.smtp.starttls.enable", "true");
                props.put("mail.smtp.starttls.required", "true");
            }
            case SSL -> props.put("mail.smtp.ssl.enable", "true");
        }
        if (tlsSocketFactory != null) {
            props.put("mail.smtp.ssl.socketFactory", tlsSocketFactory);
        }
        return props;
    }

    private static void closeQuietly(String purpose, Transport transport) {
        try {
            transport.close();
        } catch (MessagingException | RuntimeException e) {
            // 전송 결과는 이미 정해졌다. QUIT·닫기 실패는 발송 성패를 바꾸지 않는다.
            log.warn("{} close failed. cause={}", purpose, rootCause(e));
        }
    }

    private static NotDeliveredException notDelivered(String purpose, String stage, MessagingException e) {
        log.error("{} rejected. stage={} cause={} reply={}", purpose, stage, rootCause(e), replyCode(e));
        return new NotDeliveredException();
    }

    private static DeliveryOutcomeUnknownException outcomeUnknown(String purpose, String stage, MessagingException e) {
        log.error("{} outcome unknown. stage={} cause={} reply={}", purpose, stage, rootCause(e), replyCode(e));
        return new DeliveryOutcomeUnknownException();
    }

    /** 가장 안쪽 원인의 클래스명. 메시지는 쓰지 않는다. */
    static String rootCause(Throwable e) {
        Throwable current = e;
        for (int depth = 0; depth < 10; depth++) {
            Throwable next = current instanceof MessagingException m && m.getNextException() != null
                    ? m.getNextException()
                    : current.getCause();
            if (next == null || next == current) {
                break;
            }
            current = next;
        }
        return current.getClass().getSimpleName();
    }

    static int replyCode(Throwable e) {
        Throwable current = e;
        for (int depth = 0; depth < 10 && current != null; depth++) {
            if (current instanceof SMTPSendFailedException failed) {
                return failed.getReturnCode();
            }
            if (current instanceof SMTPAddressFailedException failed) {
                return failed.getReturnCode();
            }
            current = current instanceof MessagingException m && m.getNextException() != null
                    ? m.getNextException()
                    : current.getCause();
        }
        return 0;
    }

    /** 서버가 메시지를 받았는지 알 수 없는 실패. 발급 코드는 무효화하지 않는다(메시지에 주소·코드를 넣지 않는다). */
    public static class DeliveryOutcomeUnknownException extends RuntimeException {

        public DeliveryOutcomeUnknownException() {
            super("password reset mail delivery outcome unknown");
        }
    }
}
