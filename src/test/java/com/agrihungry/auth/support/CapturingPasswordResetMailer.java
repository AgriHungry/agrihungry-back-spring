package com.agrihungry.auth.support;

import com.agrihungry.auth.mail.PasswordResetMailer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 테스트 전용 발송 대역. 아무것도 밖으로 보내지 않고 메모리에만 담는다. 재설정 메일과 가입 확인 메일은 따로 담는다. */
public class CapturingPasswordResetMailer implements PasswordResetMailer {

    public record Mail(String email, String code) {}

    private final BlockingQueue<Mail> sent = new LinkedBlockingQueue<>();
    private final BlockingQueue<Mail> signupSent = new LinkedBlockingQueue<>();
    private final BlockingQueue<Mail> withdrawalSent = new LinkedBlockingQueue<>();
    private final BlockingQueue<Notice> noticeSent = new LinkedBlockingQueue<>();

    public record Notice(String email, String subject, String text) {}

    private final AtomicReference<Consumer<Mail>> behavior = new AtomicReference<>(mail -> {});

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public void send(String email, String code) {
        Mail mail = new Mail(email, code);
        sent.add(mail);
        behavior.get().accept(mail);
    }

    @Override
    public void sendSocialSignupCode(String email, String code) {
        Mail mail = new Mail(email, code);
        signupSent.add(mail);
        behavior.get().accept(mail);
    }

    @Override
    public void sendWithdrawalCode(String email, String code) {
        Mail mail = new Mail(email, code);
        withdrawalSent.add(mail);
        behavior.get().accept(mail);
    }

    @Override
    public void sendNotice(String email, String subject, String text) {
        noticeSent.add(new Notice(email, subject, text));
    }

    /** 알림 메일(구독 결제 안내) 발송을 기다린다. 시간 안에 없으면 {@code null}. */
    public Notice awaitNotice(long millis) {
        try {
            return noticeSent.poll(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** 탈퇴 확인 메일 발송을 기다린다. 시간 안에 없으면 {@code null}. */
    public Mail awaitWithdrawal(long millis) {
        return poll(withdrawalSent, millis);
    }

    public void reset() {
        sent.clear();
        signupSent.clear();
        withdrawalSent.clear();
        noticeSent.clear();
        behavior.set(mail -> {});
    }

    /** 이후 발송에서 실행할 동작(예외 던지기·대기). */
    public void onSend(Consumer<Mail> next) {
        behavior.set(next);
    }

    /** 재설정 메일 발송을 기다린다. 시간 안에 없으면 {@code null}. */
    public Mail await(long millis) {
        return poll(sent, millis);
    }

    /** 가입 확인 메일 발송을 기다린다. 시간 안에 없으면 {@code null}. */
    public Mail awaitSignup(long millis) {
        return poll(signupSent, millis);
    }

    private static Mail poll(BlockingQueue<Mail> queue, long millis) {
        try {
            return queue.poll(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
