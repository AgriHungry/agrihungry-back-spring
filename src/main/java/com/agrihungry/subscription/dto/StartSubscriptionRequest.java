package com.agrihungry.subscription.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param authKey 카드 등록창이 성공 주소로 돌려준 일회성 인증 키
 * @param termsVersion 회원이 동의한 유료 약관 버전
 */
public record StartSubscriptionRequest(
        @NotBlank(message = "카드 등록 정보가 없습니다.") @Size(max = 300, message = "카드 등록 정보가 너무 깁니다.")
        String authKey,

        @NotBlank(message = "유료 약관 동의가 필요합니다.") @Size(max = 40, message = "약관 버전이 너무 깁니다.")
        String termsVersion) {

    /** 로그·예외 메시지에 인증 키가 남지 않도록 가린다. */
    @Override
    public String toString() {
        return "StartSubscriptionRequest[]";
    }
}
