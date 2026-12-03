package com.agrihungry.auth.mail;

/**
 * 재설정 코드 메일 발송 수단. 구현은 이메일·코드를 로그나 예외 메시지에 남기지 않아야 한다. 발송 실패는 예외로 알린다. 메일이 나가지 않은 것이 확실하면
 * {@link NotDeliveredException}, 타임아웃처럼 나갔는지 알 수 없으면 그 밖의 예외다.
 */
public interface PasswordResetMailer {

    /** 발송 수단이 구성되었는지. 거짓이면 A-10은 코드를 만들지 않고 503으로 닫는다. 이메일과 무관해야 한다. */
    boolean isAvailable();

    void send(String email, String code);

    /** 수신자에게 전달되지 않은 것이 확실한 실패(발송 거절 등). 해당 발급 코드는 무효가 된다. */
    class NotDeliveredException extends RuntimeException {

        public NotDeliveredException() {
            super("password reset mail not delivered");
        }
    }
}
