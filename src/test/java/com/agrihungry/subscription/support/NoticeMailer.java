package com.agrihungry.subscription.support;

import com.agrihungry.auth.mail.PasswordResetMailer;
import java.util.ArrayList;
import java.util.List;

/** 결제 실패 안내만 받는 메일 대역. 밖으로 보내지 않는다. 코드 메일은 부르면 실패한다. */
public class NoticeMailer implements PasswordResetMailer {

    public record Sent(String email, String subject, String text) {}

    public final List<Sent> sent = new ArrayList<>();

    /** 메일 발송이 켜져 있는지. */
    public boolean available = true;

    /** 이후 발송에서 던질 예외. {@code null}이면 받는다. */
    public RuntimeException failure;

    @Override
    public boolean isAvailable() {
        return available;
    }

    @Override
    public void send(String email, String code) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void sendSocialSignupCode(String email, String code) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void sendWithdrawalCode(String email, String code) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void sendNotice(String email, String subject, String text) {
        if (failure != null) {
            throw failure;
        }
        sent.add(new Sent(email, subject, text));
    }
}
