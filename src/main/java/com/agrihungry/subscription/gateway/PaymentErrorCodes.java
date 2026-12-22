package com.agrihungry.subscription.gateway;

import java.util.List;
import java.util.Set;

/** 결제사(토스) 오류 코드의 분류. 목록은 여기에만 둔다. 실측 상태 코드는 계약 문서 6장. */
public final class PaymentErrorCodes {

    /** 자동결제 승인이 실패했을 때의 갈래. HTTP 상태가 아니라 코드로 정한다. */
    public enum Approval {
        /** 회원 카드 사정. 청구되지 않았다. */
        CARD,
        /** 그 구독의 결제 수단을 못 쓰게 됐다. 청구되지 않았고, 카드를 다시 등록해야 풀리므로 카드 거절처럼 다룬다. */
        UNUSABLE_METHOD,
        /** 처리됐는지 모른다. 조회로 맞춘다. */
        INDETERMINATE,
        /** 가맹점 쪽 문제이거나 모르는 코드. 청구되지 않았지만 회원 탓이 아니다. */
        NOT_MEMBER_FAULT
    }

    private static final List<String> CARD_PREFIXES =
            List.of("REJECT_", "INVALID_REJECT_", "INVALID_STOPPED_", "INVALID_CARD_", "EXCEED_");
    private static final Set<String> CARD_CODES =
            Set.of("NOT_SUPPORTED_CARD_TYPE", "NOT_AVAILABLE_PAYMENT", "INVALID_PASSWORD");

    private static final Set<String> UNUSABLE_METHOD_CODES = Set.of(
            "NOT_MATCHES_CUSTOMER_KEY", "ALREADY_REMOVED_BILLING_KEY", "INVALID_BILL_KEY_REQUEST", "NOT_FOUND_BILLING");

    /** 요청한 일이 되었거나 되고 있을 수 있는 코드. */
    private static final Set<String> INDETERMINATE_CODES = Set.of(
            "PROVIDER_ERROR",
            "IDEMPOTENT_REQUEST_PROCESSING",
            "ALREADY_PROCESSED_PAYMENT",
            "ALREADY_CANCELED_PAYMENT",
            "DUPLICATED_ORDER_ID");

    private static final List<String> INDETERMINATE_PREFIXES = List.of("FAILED_", "UNKNOWN_");

    /** 빌링키 삭제에서 "결제사에 그 키가 없다"는 뜻의 코드. */
    private static final Set<String> BILLING_KEY_GONE_CODES =
            Set.of("ALREADY_REMOVED_BILLING_KEY", "INVALID_BILL_KEY_REQUEST", "NOT_FOUND_BILLING");

    /** 발급·취소·조회에서 회원의 카드와 무관한 거절. */
    private static final Set<String> PROVIDER_FAULT_CODES = Set.of(
            "UNAUTHORIZED_KEY",
            "INVALID_API_KEY",
            "INCORRECT_BASIC_AUTH_FORMAT",
            "FORBIDDEN_REQUEST",
            "NOT_SUPPORTED_METHOD",
            "INVALID_REQUEST",
            "INVALID_BILL_KEY_REQUEST",
            "NOT_MATCHES_CUSTOMER_KEY");

    /** 403이어도 회원의 카드나 그 결제 건의 사유인 코드의 접두어(한도·잔액, 취소 불가 등). */
    private static final List<String> PAYMENT_REASON_PREFIXES =
            List.of("REJECT_", "INVALID_", "EXCEED_", "NOT_CANCELABLE_", "NOT_AVAILABLE_");

    private PaymentErrorCodes() {}

    public static Approval approval(String code) {
        if (indeterminate(code)) {
            return Approval.INDETERMINATE;
        }
        if (UNUSABLE_METHOD_CODES.contains(code)) {
            return Approval.UNUSABLE_METHOD;
        }
        return CARD_CODES.contains(code) || startsWithAny(code, CARD_PREFIXES)
                ? Approval.CARD
                : Approval.NOT_MEMBER_FAULT;
    }

    static boolean indeterminate(String code) {
        return INDETERMINATE_CODES.contains(code) || startsWithAny(code, INDETERMINATE_PREFIXES);
    }

    static boolean billingKeyGone(String code) {
        return BILLING_KEY_GONE_CODES.contains(code);
    }

    /** 승인이 아닌 호출(발급·취소·삭제·조회)의 확정 거절이 설정 문제인가. */
    static boolean providerFault(int status, String code) {
        return status == 401
                || PROVIDER_FAULT_CODES.contains(code)
                || (status == 403 && !startsWithAny(code, PAYMENT_REASON_PREFIXES));
    }

    private static boolean startsWithAny(String code, List<String> prefixes) {
        return prefixes.stream().anyMatch(code::startsWith);
    }
}
