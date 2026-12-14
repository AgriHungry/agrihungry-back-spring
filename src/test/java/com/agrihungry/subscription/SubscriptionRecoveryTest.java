package com.agrihungry.subscription;

import static com.agrihungry.subscription.support.SubscriptionFixture.MEMBER;
import static com.agrihungry.subscription.support.SubscriptionFixture.TERMS;
import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.PaymentSnapshot;
import com.agrihungry.subscription.service.SubscriptionWithdrawal;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper.Payment;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper.Sub;
import com.agrihungry.subscription.support.SubscriptionFixture;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 주기 처리의 실패 갈래: 회원 탓이 아닌 실패, 원인 모름, 자동 환불 재전송, 실행 제한, 밀린 회차. 메모리 매퍼 + 가짜 결제사 + 고정 시계. */
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionRecoveryTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 10, 0);
    private static final LocalDateTime FIRST_END = LocalDateTime.of(2027, 1, 11, 10, 0);

    private final SubscriptionFixture fx = new SubscriptionFixture();

    private void run(Duration after) {
        fx.clock.advance(after);
        fx.cycle.runOnce();
    }

    /** 구독하고 첫 기간 끝으로 옮긴다(아직 실행하지 않는다). */
    private void renewalDue() {
        fx.subscribe();
        fx.clock.advance(Duration.between(START, FIRST_END));
    }

    private Sub subscription() {
        return fx.mapper.onlySubscription();
    }

    private Payment payment(int index) {
        return List.copyOf(fx.mapper.payments.values()).get(index);
    }

    private static GatewayResult<Optional<PaymentSnapshot>> found(String status, String failureCode) {
        return new GatewayResult.Success<>(Optional.of(
                new PaymentSnapshot("pk_found", status, Instant.parse("2027-01-11T01:00:00Z"), failureCode)));
    }

    private static GatewayResult<Optional<PaymentSnapshot>> notFound() {
        return new GatewayResult.Success<>(Optional.empty());
    }

    private static <T> GatewayResult<T> timeout() {
        return new GatewayResult.Unknown<>("TIMEOUT");
    }

    private void assertMemberUntouched() {
        assertThat(subscription().status).isEqualTo("ACTIVE");
        assertThat(subscription().end).isEqualTo(FIRST_END);
        assertThat(subscription().retryCount).isZero();
        assertThat(subscription().pastDueSince).isNull();
    }

    // ---------------------------------------------------------------- 회원 탓이 아닌 실패

    @Test
    @DisplayName("모르는 코드: 회원 상태를 두고 처음 24시간은 1시간, 그 뒤는 하루 간격. 매번 ERROR, 결제 내역에는 없다")
    void merchantFaultRetriesSlowDown(CapturedOutput output) {
        renewalDue();
        fx.gateway.approveResult = new GatewayResult.Declined<>("SOMETHING_NEW", true);
        fx.cycle.runOnce();

        assertMemberUntouched();
        assertThat(subscription().nextBillingAt).isEqualTo(FIRST_END.plusHours(1));
        for (int hour = 1; hour <= 23; hour++) {
            run(Duration.ofHours(1));
            assertThat(subscription().nextBillingAt).isEqualTo(FIRST_END.plusHours(hour + 1));
        }
        run(Duration.ofHours(1));
        assertThat(subscription().nextBillingAt).isEqualTo(FIRST_END.plusHours(48));
        run(Duration.ofHours(23));
        assertThat(fx.gateway.charges).hasSize(26);
        run(Duration.ofHours(1));

        assertThat(fx.gateway.charges).hasSize(27);
        assertThat(subscription().nextBillingAt).isEqualTo(FIRST_END.plusHours(72));
        assertMemberUntouched();
        assertThat(output.getAll().split("check keys and contract", -1)).hasSize(27);
        assertThat(fx.service.payments(MEMBER).payments())
                .singleElement()
                .satisfies(p -> assertThat(p.status()).isEqualTo("SUCCEEDED"));
    }

    // ---------------------------------------------------------------- 원인 모름

    /** 갱신 승인이 시간 초과되고 5분 뒤 조회에 주문이 없어 닫힌다. */
    private void closedUnconfirmed() {
        renewalDue();
        fx.gateway.approveResult = timeout();
        fx.cycle.runOnce();
        fx.gateway.findResult = notFound();
        run(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("조회 404: 카드 거절로 세지 않고 닫은 뒤 다음 실행에서 새 주문 번호로 시도한다")
    void notFoundIsNotADecline() {
        closedUnconfirmed();

        assertMemberUntouched();
        assertThat(payment(1).status).isEqualTo("FAILED");
        assertThat(payment(1).failureKind).isEqualTo("UNCONFIRMED");
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(fx.service.payments(MEMBER).payments()).hasSize(1);

        fx.gateway.approveResult = null;
        run(Duration.ofMinutes(1));

        assertThat(fx.gateway.lookups).containsExactly(payment(1).orderNo, payment(1).orderNo);
        assertThat(fx.gateway.charges)
                .extracting(c -> c.orderId())
                .doesNotHaveDuplicates()
                .hasSize(3);
        assertThat(subscription().end).isEqualTo(FIRST_END.plusMonths(1));
    }

    @Test
    @DisplayName("새 승인 전의 재조회에서 DONE이면 그것을 승인으로 반영하고 새 승인을 보내지 않는다")
    void lateDoneIsAppliedInsteadOfCharging() {
        closedUnconfirmed();

        fx.gateway.findResult = found("DONE", null);
        run(Duration.ofMinutes(1));

        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(payment(1).status).isEqualTo("SUCCEEDED");
        assertThat(payment(1).failureKind).isNull();
        assertThat(payment(1).paymentKey).isEqualTo("pk_found");
        assertThat(subscription().end).isEqualTo(FIRST_END.plusMonths(1));
    }

    @Test
    @DisplayName("재조회가 결과 불명이면 새 승인을 보내지 않는다")
    void unconfirmableRecheckBlocksCharging() {
        closedUnconfirmed();

        fx.gateway.findResult = timeout();
        run(Duration.ofMinutes(1));

        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(payment(1).status).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("원인 모름이 같은 회차에서 3번 이어지면 1시간 간격이 된다")
    void repeatedUnconfirmedSlowsDown(CapturedOutput output) {
        closedUnconfirmed();
        for (int i = 0; i < 2; i++) {
            run(Duration.ofMinutes(1));
            run(Duration.ofMinutes(5));
        }

        assertThat(fx.gateway.charges).hasSize(4);
        assertThat(fx.mapper.payments.values())
                .extracting(p -> p.failureKind)
                .containsExactly(null, "UNCONFIRMED", "UNCONFIRMED", "UNCONFIRMED");
        assertThat(subscription().nextBillingAt)
                .isEqualTo(FIRST_END.plusMinutes(17).plusHours(1));
        assertThat(output.getAll()).contains("payment keeps going unconfirmed");
        run(Duration.ofMinutes(59));
        assertThat(fx.gateway.charges).hasSize(4);
        assertMemberUntouched();
    }

    @ParameterizedTest(name = "ABORTED {0} → {1} {2}")
    @CsvSource(
            nullValues = "-",
            value = {
                "REJECT_CARD_COMPANY, PAST_DUE, -",
                "NOT_MATCHES_CUSTOMER_KEY, PAST_DUE, -",
                "INVALID_REQUEST, ACTIVE, MERCHANT",
                "SOMETHING_NEW, ACTIVE, MERCHANT",
                "PROVIDER_ERROR, ACTIVE, UNCONFIRMED",
                "-, ACTIVE, UNCONFIRMED"
            })
    @DisplayName("조회가 ABORTED면 failure.code로 분류하고 결과 불명으로 남기지 않는다")
    void abortedUsesFailureCode(String code, String status, String kind) {
        renewalDue();
        fx.gateway.approveResult = timeout();
        fx.cycle.runOnce();

        fx.gateway.findResult = found("ABORTED", code);
        run(Duration.ofMinutes(5));

        assertThat(payment(1).status).isEqualTo("FAILED");
        assertThat(payment(1).failureKind).isEqualTo(kind);
        assertThat(payment(1).failureCode).isEqualTo(code == null ? "ABORTED" : code);
        assertThat(subscription().status).isEqualTo(status);
    }

    // ---------------------------------------------------------------- 자동 환불

    /** 첫 결제 결과를 모르는 채 탈퇴했고 결제사에는 승인돼 있다. */
    private void approvedUnderEndedSubscription() {
        fx.service.start(MEMBER, "fake-pay-unknown", TERMS);
        new SubscriptionWithdrawal(fx.mapper).record(MEMBER, START);
        fx.gateway.findResult = found("DONE", null);
    }

    private String refundKey(int attempt) {
        return "autorefund-" + fx.mapper.onlyPayment().orderNo + "-" + attempt;
    }

    private void runRefunds(int times) {
        for (int i = 0; i < times; i++) {
            run(Duration.ofMinutes(5));
        }
    }

    private void assertRefundPending(int attempts) {
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("UNKNOWN");
        assertThat(fx.mapper.onlyPayment().refundRequestedAt).isNotNull();
        assertThat(fx.mapper.onlyPayment().refundAttempts).isEqualTo(attempts);
    }

    private void assertKeptCharged(String code, CapturedOutput output) {
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("SUCCEEDED");
        assertThat(fx.mapper.onlyPayment().refundRequestedAt).isNull();
        assertThat(fx.mapper.onlyPayment().failureCode).isEqualTo(code);
        assertThat(output.getAll()).contains("수동 환불 필요");
    }

    @Test
    @DisplayName("환불 요청을 적고 취소를 보내기 전에 멈췄으면 횟수 없이 첫 멱등키로 보낸다")
    void interruptedAutoRefundIsSent() {
        approvedUnderEndedSubscription();
        // 상한이 1이어도 보내지 않은 요청은 횟수가 아니다.
        fx.mapper.requestAutoRefund(fx.mapper.onlyPayment().id, 1, START);
        fx.gateway.cancelResult = new GatewayResult.Success<>(null);

        run(Duration.ofMinutes(5));

        assertThat(fx.gateway.cancels).containsExactly(refundKey(1));
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
    }

    @Test
    @DisplayName("자동 환불이 장애로 6번 실패해도 포기하지 않고 같은 멱등키로 보낸다")
    void autoRefundOutageIsNotCounted(CapturedOutput output) {
        approvedUnderEndedSubscription();
        fx.gateway.cancelResult = timeout();

        runRefunds(6);

        assertThat(fx.gateway.cancels).hasSize(6).containsOnly(refundKey(1));
        assertRefundPending(0);
        assertThat(output.getAll()).doesNotContain("수동 환불 필요", "still unresolved");
    }

    @Test
    @DisplayName("자동 환불 거절은 시도마다 다른 멱등키로 5번 보낸 뒤 수동 환불 ERROR로 멈춘다")
    void refusedAutoRefundGivesUpAtLimit(CapturedOutput output) {
        approvedUnderEndedSubscription();
        fx.gateway.cancelResult = new GatewayResult.Declined<>("FORBIDDEN_REQUEST", true);

        runRefunds(7);

        assertThat(fx.gateway.cancels)
                .containsExactly(refundKey(1), refundKey(2), refundKey(3), refundKey(4), refundKey(5));
        assertKeptCharged("FORBIDDEN_REQUEST", output);
    }

    @Test
    @DisplayName("장애가 아닌 결과 불명도 세고 새 키를 쓰며 상한 뒤에 멈춘다")
    void indeterminateAutoRefundGivesUpAtLimit(CapturedOutput output) {
        approvedUnderEndedSubscription();
        fx.gateway.cancelResult = new GatewayResult.Unknown<>("HTTP_409", false);

        runRefunds(7);

        assertThat(fx.gateway.cancels).hasSize(5).doesNotHaveDuplicates();
        assertKeptCharged("AUTO_REFUND_NOT_APPLIED", output);
    }

    @Test
    @DisplayName("장애와 거절이 섞이면 거절만 세고, 장애 뒤에는 같은 키를 다시 쓴다")
    void autoRefundCountsOnlyNonOutage() {
        approvedUnderEndedSubscription();

        fx.gateway.cancelResult = timeout();
        runRefunds(2);
        fx.gateway.cancelResult = new GatewayResult.Declined<>("FORBIDDEN_REQUEST", true);
        runRefunds(1);
        fx.gateway.cancelResult = timeout();
        runRefunds(2);

        assertThat(fx.gateway.cancels)
                .containsExactly(refundKey(1), refundKey(1), refundKey(1), refundKey(2), refundKey(2));
        assertRefundPending(1);
    }

    @Test
    @DisplayName("자동 환불 요청이 하루를 넘도록 끝나지 않으면 시도하는 실행마다 ERROR")
    void overdueAutoRefundIsReported(CapturedOutput output) {
        approvedUnderEndedSubscription();
        fx.gateway.cancelResult = timeout();
        runRefunds(1);
        assertThat(output.getAll()).doesNotContain("still unresolved");

        run(Duration.ofDays(1));
        runRefunds(1);

        assertThat(output.getAll().split("still unresolved. kind=auto-refund", -1))
                .hasSize(3);
    }

    @Test
    @DisplayName("취소가 장애였는데 조회가 CANCELED면 완료이고 다시 보내지 않는다")
    void unknownAutoRefundConfirmedByLookup() {
        approvedUnderEndedSubscription();
        fx.gateway.cancelResult = timeout();
        run(Duration.ofMinutes(5));

        fx.gateway.findResult = found("CANCELED", null);
        run(Duration.ofMinutes(5));

        assertThat(fx.gateway.cancels).hasSize(1);
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
        assertThat(subscription().endReason).isEqualTo("WITHDRAWN");
    }

    // ---------------------------------------------------------------- 결제 중 해지

    @Test
    @DisplayName("갱신 결제가 진행 중일 때 해지하면 연장하지 않고 환불한 뒤 원래 기간 끝으로 끝낸다")
    void canceledWhileRenewalInFlight() {
        renewalDue();
        fx.gateway.approveResult = timeout();
        fx.cycle.runOnce();
        fx.service.cancel(MEMBER);

        // 늦게 도착한 승인 응답도 연장하지 않는다.
        fx.ledger.approved(MEMBER, subscription().id, payment(1).orderNo, 2, new ApprovedPayment("pk_found", null));
        assertThat(payment(1).status).isEqualTo("UNKNOWN");
        assertThat(subscription().end).isEqualTo(FIRST_END);

        fx.gateway.findResult = found("DONE", null);
        fx.gateway.cancelResult = new GatewayResult.Success<>(null);
        run(Duration.ofMinutes(5));

        assertThat(fx.gateway.cancels).hasSize(1);
        assertThat(payment(1).status).isEqualTo("REFUNDED");
        assertThat(payment(0).status).isEqualTo("SUCCEEDED");
        assertThat(subscription().status).isEqualTo("EXPIRED");
        assertThat(subscription().endReason).isEqualTo("CANCELED");
        assertThat(subscription().end).isEqualTo(FIRST_END);
        assertThat(subscription().benefitUntil).isEqualTo(FIRST_END);
    }

    // ---------------------------------------------------------------- 실행 제한

    private void dueSubscriptions(int count) {
        for (int i = 0; i < count; i++) {
            fx.service.start(MEMBER + i, "fake-ok", TERMS);
        }
        fx.clock.advance(Duration.between(START, FIRST_END));
        fx.gateway.charges.clear();
    }

    @Test
    @DisplayName("시간 예산(2분)을 넘으면 새 행을 가져가지 않는다")
    void runBudget() {
        dueSubscriptions(3);
        fx.gateway.onApprove = () -> fx.clock.advance(Duration.ofMinutes(1));

        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(fx.mapper.subscriptions.values())
                .last()
                .satisfies(s -> assertThat(s.leaseUntil).isNull());

        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(3);
    }

    @Test
    @DisplayName("결제사가 응답하지 못하면 그 실행의 남은 결제사 호출을 하지 않는다")
    void stopsCallingAfterOutage() {
        dueSubscriptions(3);
        fx.mapper.requestDeletion(fx.mapper.methods.values().iterator().next().id, START);
        fx.gateway.approveResult = timeout();

        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).hasSize(1);
        assertThat(fx.gateway.deletedKeys).isEmpty();
    }

    @Test
    @DisplayName("한 건에만 해당하는 결과 불명(처리 중·중복)은 다음 행을 막지 않는다")
    void indeterminateRowDoesNotStopRun() {
        dueSubscriptions(3);
        fx.gateway.approveResult = new GatewayResult.Unknown<>("HTTP_400", false);

        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).hasSize(3);
    }

    @Test
    @DisplayName("한 실행의 승인은 5건까지이고 한 구독에 한 번이다")
    void approvalsPerRun() {
        dueSubscriptions(7);

        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(5);
        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).hasSize(7);
        assertThat(fx.gateway.charges).extracting(c -> c.customerKey()).doesNotHaveDuplicates();
    }

    // ---------------------------------------------------------------- 밀린 회차

    @Test
    @DisplayName("새 기간 끝보다 늦게 승인되면 지난 기간을 건너뛰고 승인 시각부터 한 달이다")
    void skipsOverduePeriods() {
        fx.subscribe();
        fx.clock.setTo(Instant.parse("2027-03-20T01:00:00Z"));
        fx.cycle.runOnce();
        run(Duration.ofMinutes(5));

        LocalDateTime paidAt = LocalDateTime.of(2027, 3, 20, 10, 0);
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(subscription().start).isEqualTo(paidAt);
        assertThat(subscription().end).isEqualTo(paidAt.plusMonths(1));
        assertThat(subscription().nextBillingAt).isEqualTo(paidAt.plusMonths(1));

        fx.clock.setTo(Instant.parse("2027-04-20T01:00:00Z"));
        fx.cycle.runOnce();

        assertThat(subscription().start).isEqualTo(paidAt.plusMonths(1));
        assertThat(subscription().end).isEqualTo(paidAt.plusMonths(2));
        assertThat(fx.mapper.payments.values()).extracting(p -> p.sequenceNo).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("주기 처리가 며칠 멈췄다 승인되면 쓰지 못한 날을 청구하지 않고 승인 시각부터 한 달이다")
    void lateByDaysRestartsPeriod() {
        renewalDue();
        run(Duration.ofDays(20));

        LocalDateTime paidAt = FIRST_END.plusDays(20);
        assertThat(subscription().start).isEqualTo(paidAt);
        assertThat(subscription().end).isEqualTo(paidAt.plusMonths(1));
        assertThat(subscription().anchorSequence).isEqualTo(1);
    }
}
