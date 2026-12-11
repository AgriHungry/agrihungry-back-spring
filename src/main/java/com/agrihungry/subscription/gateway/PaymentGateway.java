package com.agrihungry.subscription.gateway;

import java.time.Instant;
import java.util.Optional;

/**
 * 결제사. 구현은 던지지 않고 {@link GatewayResult}로 답하며, 스스로 다시 보내지 않는다. DB 트랜잭션 밖에서 부른다. 시크릿 키·빌링키·authKey·customerKey·카드 번호를
 * 로그·예외 문구에 넣지 않는다.
 */
public interface PaymentGateway {

    GatewayResult<IssuedBillingKey> issueBillingKey(String authKey, String customerKey);

    GatewayResult<ApprovedPayment> approve(Charge charge);

    /** 전액 취소. */
    GatewayResult<Void> cancel(String paymentKey, String reason, String idempotencyKey);

    /** 이미 없는 빌링키도 성공이다. */
    GatewayResult<Void> deleteBillingKey(String billingKey);

    /** 주문 번호의 결제. 결제사에 그 주문이 없으면 성공이며 빈 값이다(결과 맞추기용). */
    GatewayResult<Optional<PaymentSnapshot>> findByOrderId(String orderId);

    /** @param cardLast4 결제사가 가려 보낸 번호의 끝 4글자(가림 문자 포함, 예 {@code 789*}). 없으면 {@code null} */
    record IssuedBillingKey(String billingKey, String cardIssuerCode, String cardLast4) {
        @Override
        public String toString() {
            return "IssuedBillingKey[]";
        }
    }

    record Charge(
            String billingKey,
            String customerKey,
            String orderId,
            String orderName,
            int amount,
            String idempotencyKey) {
        @Override
        public String toString() {
            return "Charge[orderId=" + orderId + ", amount=" + amount + "]";
        }
    }

    record ApprovedPayment(String paymentKey, Instant approvedAt) {}

    /**
     * @param status 결제사의 상태 문자열({@code DONE}, {@code CANCELED} 등)
     * @param failureCode 실패한 결제({@code ABORTED} 등)의 사유 코드. 없으면 {@code null}
     */
    record PaymentSnapshot(String paymentKey, String status, Instant approvedAt, String failureCode) {

        public PaymentSnapshot(String paymentKey, String status, Instant approvedAt) {
            this(paymentKey, status, approvedAt, null);
        }
    }
}
