package com.agrihungry.auth.mail;

import org.springframework.stereotype.Component;

/** 기본 구현. 저장소의 배포 계약에 메일 발송 설정이 없어 운영 어댑터를 두지 않는다. 아무것도 보내거나 기록하지 않고 사용 불가로 닫는다. */
@Component
public class UnconfiguredPasswordResetMailer implements PasswordResetMailer {

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public void send(String email, String code) {
        throw new IllegalStateException("password reset mail is not configured");
    }
}
