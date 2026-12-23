package com.agrihungry.subscription;

import static com.agrihungry.subscription.support.SubscriptionFixture.MEMBER;
import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper.Payment;
import com.agrihungry.subscription.support.SubscriptionFixture;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 갱신이 거절돼 PAST_DUE가 된 뒤의 재시도 청구(계약 4.1 「갱신 금액」). 메모리 매퍼 + 가짜 결제사 + 고정 시계. 실제 SQL은 {@code SubscriptionIntegrationTest}가 본다.
 */
class SubscriptionPastDueRetryTest {

    /** 첫 승인 금액. 설정 가격(990·1,990)과 구분되게 바꿔 둔다. */
    private static final int PAID = 770;

    private final SubscriptionFixture fx = new SubscriptionFixture();

    /** 770원을 승인한 구독의 첫 갱신을 카드 거절로 만들어 PAST_DUE로 옮긴다. */
    private void toPastDue() {
        fx.subscribe();
        payment(0).amount = PAID;
        fx.clock.advance(Duration.between(LocalDateTime.of(2026, 12, 11, 10, 0), LocalDateTime.of(2027, 1, 11, 10, 0)));
        fx.gateway.approveResult = new GatewayResult.Declined<>("REJECT_CARD_PAYMENT");
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("PAST_DUE");
    }

    private Payment payment(int index) {
        return List.copyOf(fx.mapper.payments.values()).get(index);
    }

    @Test
    @DisplayName("PAST_DUE 재시도는 첫 갱신 시도와 같은 마지막 승인 금액을 청구하고 거절된 결제 행의 금액은 보지 않는다")
    void retryChargesLastApprovedAmountIgnoringDeclinedRows() {
        toPastDue();
        assertThat(payment(1).status).isEqualTo("FAILED");
        // 거절된 행이 계산에 섞이면 드러나도록 금액을 다르게 둔다.
        payment(1).amount = 1_234;

        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();
        payment(2).amount = 4_321;
        fx.clock.advance(Duration.ofDays(2));
        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).extracting(Charge::amount).containsExactly(990, PAID, PAID, PAID);
        assertThat(payment(3).amount).isEqualTo(PAID);
    }

    @Test
    @DisplayName("가입 뒤 설정 가격이 바뀌어도 PAST_DUE 재시도는 마지막 승인 금액을 청구하고 nextBillingAmount도 그 금액이다")
    void retryIgnoresChangedPlanAmount() {
        toPastDue();
        var repriced = fx.serviceWithAmount(1_990);
        assertThat(repriced.view(MEMBER).nextBillingAmount()).isEqualTo(PAID);

        fx.clock.advance(Duration.ofDays(1));
        fx.cycleWithAmount(1_990).runOnce();

        assertThat(fx.gateway.charges).extracting(Charge::amount).containsExactly(990, PAID, PAID);
        assertThat(payment(2).amount).isEqualTo(PAID);
    }

    @Test
    @DisplayName("재시도가 승인되면 그 금액으로 결제 행이 남고 다음 주기 청구와 nextBillingAmount가 그 금액이다")
    void approvedRetryAmountCarriesToNextCycle() {
        toPastDue();
        fx.gateway.approveResult = null;
        fx.clock.advance(Duration.ofDays(1));
        fx.cycleWithAmount(1_990).runOnce();

        assertThat(payment(2).status).isEqualTo("SUCCEEDED");
        assertThat(payment(2).sequenceNo).isEqualTo(2);
        assertThat(payment(2).amount).isEqualTo(PAID);
        // 이후의 금액이 첫 결제 행이 아니라 승인된 재시도 행에서 오는지 가른다.
        payment(0).amount = 555;
        MySubscription mine = fx.serviceWithAmount(1_990).view(MEMBER);
        assertThat(mine.status()).isEqualTo("ACTIVE");
        assertThat(mine.nextBillingAmount()).isEqualTo(PAID);

        fx.clock.advance(Duration.ofDays(30));
        fx.cycleWithAmount(1_990).runOnce();

        assertThat(fx.gateway.charges).hasSize(4);
        assertThat(fx.gateway.charges.getLast().amount()).isEqualTo(PAID);
        assertThat(payment(3).sequenceNo).isEqualTo(3);
        assertThat(payment(3).amount).isEqualTo(PAID);
    }

    @Test
    @DisplayName("PAST_DUE 재시도는 같은 회차라도 시도마다 주문 번호와 멱등키가 다르다")
    void retriesUseNewOrderNumbers() {
        toPastDue();
        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();
        fx.clock.advance(Duration.ofDays(2));
        fx.cycle.runOnce();

        List<Charge> renewals = fx.gateway.charges.subList(1, fx.gateway.charges.size());
        long id = fx.mapper.onlySubscription().id;
        assertThat(renewals).hasSize(3).extracting(Charge::orderId).doesNotHaveDuplicates();
        for (int attempt = 1; attempt <= 3; attempt++) {
            Charge charge = renewals.get(attempt - 1);
            assertThat(charge.orderId()).startsWith("sub-" + id + "-2-" + attempt + "-");
            assertThat(charge.idempotencyKey()).isEqualTo(charge.orderId());
        }
    }
}
