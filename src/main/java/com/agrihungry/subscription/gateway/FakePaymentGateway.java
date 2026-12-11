package com.agrihungry.subscription.gateway;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 로컬·테스트용 가짜 결제사. 외부로 나가지 않는다. 카드 등록의 {@code authKey} 접두어로 어느 단계가 어떻게 끝날지 고른다(그 밖의 값은 모두 성공). 고른 값은 빌링키와 결제 키에
 * 실려 있어 재기동 뒤에도 같게 동작한다. 계약 문서의 "가짜 결제사" 표와 같아야 한다.
 */
public class FakePaymentGateway implements PaymentGateway {

    public static final String DECLINED_CODE = "REJECT_CARD_PAYMENT";

    private static final String UNKNOWN_REASON = "FAKE_TIMEOUT";

    /** authKey 접두어. */
    public enum Scenario {
        ISSUE_DECLINE("fake-issue-decline"),
        ISSUE_UNKNOWN("fake-issue-unknown"),
        PAY_DECLINE("fake-pay-decline"),
        PAY_UNKNOWN("fake-pay-unknown"),
        REFUND_DECLINE("fake-refund-decline"),
        REFUND_UNKNOWN("fake-refund-unknown"),
        DELETE_FAIL("fake-delete-fail"),
        SUCCESS("fake-ok");

        private final String prefix;

        Scenario(String prefix) {
            this.prefix = prefix;
        }

        public String prefix() {
            return prefix;
        }

        private static Scenario of(String authKey) {
            for (Scenario scenario : values()) {
                if (authKey.startsWith(scenario.prefix)) {
                    return scenario;
                }
            }
            return SUCCESS;
        }

        /** 빌링키·결제 키 {@code fake_<종류>~<시나리오>~<난수>}에서 읽는다. */
        private static Scenario carriedBy(String key) {
            String[] parts = key.split("~");
            try {
                return parts.length == 3 ? valueOf(parts[1]) : SUCCESS;
            } catch (IllegalArgumentException e) {
                return SUCCESS;
            }
        }
    }

    private final Clock clock;
    private final Map<String, PaymentSnapshot> orders = new ConcurrentHashMap<>();

    public FakePaymentGateway(Clock clock) {
        this.clock = clock;
    }

    @Override
    public GatewayResult<IssuedBillingKey> issueBillingKey(String authKey, String customerKey) {
        Scenario scenario = Scenario.of(authKey);
        return switch (scenario) {
            case ISSUE_DECLINE -> new GatewayResult.Declined<>(DECLINED_CODE);
            case ISSUE_UNKNOWN -> new GatewayResult.Unknown<>(UNKNOWN_REASON);
            default -> new GatewayResult.Success<>(new IssuedBillingKey(key("fake_billing", scenario), "11", "1234"));
        };
    }

    @Override
    public GatewayResult<ApprovedPayment> approve(Charge charge) {
        Scenario scenario = Scenario.carriedBy(charge.billingKey());
        if (scenario == Scenario.PAY_DECLINE) {
            return new GatewayResult.Declined<>(DECLINED_CODE);
        }
        if (scenario == Scenario.PAY_UNKNOWN) {
            return new GatewayResult.Unknown<>(UNKNOWN_REASON);
        }
        // 같은 주문 번호는 처음 결과를 돌려준다(멱등).
        PaymentSnapshot paid = orders.computeIfAbsent(
                charge.orderId(),
                orderId -> new PaymentSnapshot(key("fake_payment", scenario), "DONE", clock.instant()));
        return new GatewayResult.Success<>(new ApprovedPayment(paid.paymentKey(), paid.approvedAt()));
    }

    @Override
    public GatewayResult<Void> cancel(String paymentKey, String reason, String idempotencyKey) {
        Scenario scenario = Scenario.carriedBy(paymentKey);
        if (scenario == Scenario.REFUND_DECLINE) {
            return new GatewayResult.Declined<>("NOT_CANCELABLE_PAYMENT");
        }
        if (scenario == Scenario.REFUND_UNKNOWN) {
            return new GatewayResult.Unknown<>(UNKNOWN_REASON);
        }
        orders.replaceAll((orderId, paid) -> paid.paymentKey().equals(paymentKey)
                ? new PaymentSnapshot(paymentKey, "CANCELED", paid.approvedAt())
                : paid);
        return new GatewayResult.Success<>(null);
    }

    @Override
    public GatewayResult<Void> deleteBillingKey(String billingKey) {
        return Scenario.carriedBy(billingKey) == Scenario.DELETE_FAIL
                ? new GatewayResult.Unknown<>(UNKNOWN_REASON)
                : new GatewayResult.Success<>(null);
    }

    @Override
    public GatewayResult<Optional<PaymentSnapshot>> findByOrderId(String orderId) {
        return new GatewayResult.Success<>(Optional.ofNullable(orders.get(orderId)));
    }

    private static String key(String kind, Scenario scenario) {
        return kind + "~" + scenario.name() + "~" + UUID.randomUUID().toString().replace("-", "");
    }
}
