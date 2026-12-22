package com.agrihungry.auth.mail;

/**
 * 기본 구현({@code app.password-reset.mail.enabled=false}). 공급자·발신 주소가 정해지기 전까지 운영 기본값이다. 아무것도 보내거나 기록하지 않고 사용 불가로
 * 닫는다.
 */
public class UnconfiguredPasswordResetMailer implements PasswordResetMailer {

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public void send(String email, String code) {
        throw new IllegalStateException("password reset mail is not configured");
    }

    @Override
    public void sendSocialSignupCode(String email, String code) {
        throw new IllegalStateException("code mail is not configured");
    }

    @Override
    public void sendWithdrawalCode(String email, String code) {
        throw new IllegalStateException("code mail is not configured");
    }

    @Override
    public void sendNotice(String email, String subject, String text) {
        throw new IllegalStateException("notice mail is not configured");
    }
}
