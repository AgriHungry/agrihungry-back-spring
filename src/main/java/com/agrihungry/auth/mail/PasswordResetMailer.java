package com.agrihungry.auth.mail;

/**
 * 인증 코드 메일 발송 수단. 비밀번호 재설정(A-10)과 소셜 가입 이메일 확인(A-13)이 같은 발송 수단·설정을 쓰되 메일 문구는 용도별로 다르다(가입 코드에 재설정 문구를 쓰지
 * 않는다). 구현은 이메일·코드를 로그나 예외 메시지에 남기지 않아야 한다. 발송 실패는 예외로 알린다. 메일이 나가지 않은 것이 확실하면 {@link NotDeliveredException},
 * 타임아웃처럼 나갔는지 알 수 없으면 그 밖의 예외다.
 */
public interface PasswordResetMailer {

    /** 발송 수단이 구성되었는지. 거짓이면 A-10은 코드를 만들지 않고 503으로 닫는다. 이메일과 무관해야 한다. */
    boolean isAvailable();

    /** A-10 비밀번호 재설정 코드. */
    void send(String email, String code);

    /** A-13 소셜 가입 이메일 확인 코드. 재설정 문구와 다른 가입 전용 제목·본문을 쓴다. */
    void sendSocialSignupCode(String email, String code);

    /** M-18 소셜 탈퇴 본인 확인 코드. 재설정·가입 문구와 다른 탈퇴 전용 제목·본문을 쓴다. */
    void sendWithdrawalCode(String email, String code);

    /**
     * 코드가 없는 알림 메일(구독 결제 실패 안내, EXP-subscription). 제목·본문은 부르는 쪽이 만들며 메일 주소·결제 비밀 값을 넣지 않는다. 실패 분류는 코드 메일과 같다.
     */
    void sendNotice(String email, String subject, String text);

    /** 수신자에게 전달되지 않은 것이 확실한 실패(발송 거절 등). 해당 발급 코드는 무효가 된다. */
    class NotDeliveredException extends RuntimeException {

        public NotDeliveredException() {
            super("password reset mail not delivered");
        }
    }
}
