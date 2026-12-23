package com.agrihungry.subscription;

import static com.agrihungry.subscription.support.SubscriptionFixture.MEMBER;
import static com.agrihungry.subscription.support.SubscriptionFixture.TERMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.PaymentSnapshot;
import com.agrihungry.subscription.service.SubscriptionWithdrawal;
import com.agrihungry.subscription.support.InMemorySubscriptionMapper.Payment;
import com.agrihungry.subscription.support.SubscriptionFixture;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * 주기 처리(갱신·재시도·만료·맞추기·빌링키 삭제)와 카드 변경·결제 내역·보완 항목. 메모리 매퍼 + 가짜 결제사 + 고정 시계. SQL·임대 잠금은 {@code SubscriptionIntegrationTest}가
 * 실제 MySQL로 본다.
 */
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionCycleTest {

    /** 구독 시작 2026-12-11 10:00(KST). */
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 10, 0);

    private static final LocalDateTime FIRST_END = LocalDateTime.of(2027, 1, 11, 10, 0);

    private final SubscriptionFixture fx = new SubscriptionFixture();

    private static void assertCode(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    private void subscribe(String authKey) {
        fx.service.start(MEMBER, authKey, TERMS);
    }

    /** 첫 기간이 끝난 직후로 옮긴다. */
    private void toFirstPeriodEnd() {
        fx.clock.advance(Duration.between(START, FIRST_END));
    }

    private Payment payment(int index) {
        return List.copyOf(fx.mapper.payments.values()).get(index);
    }

    private static GatewayResult<Optional<PaymentSnapshot>> found(String status) {
        return new GatewayResult.Success<>(
                Optional.of(new PaymentSnapshot("pk_found", status, Instant.parse("2026-12-11T01:00:00Z"))));
    }

    private static <T> GatewayResult<T> timeout() {
        return new GatewayResult.Unknown<>("TIMEOUT");
    }

    // ---------------------------------------------------------------- 기간

    @Test
    @DisplayName("31일 시작: 2월 말일을 거쳐 3월 31일로 돌아온다")
    void periodsFromAnchor() {
        LocalDateTime anchor = LocalDateTime.of(2027, 1, 31, 9, 30);
        LocalDateTime end = BillingPeriod.endOf(anchor, 1);
        assertThat(end).isEqualTo(LocalDateTime.of(2027, 2, 28, 9, 30));
        assertThat(BillingPeriod.nextCycle(anchor, end)).isEqualTo(2);
        end = BillingPeriod.endOf(anchor, 2);
        assertThat(end).isEqualTo(LocalDateTime.of(2027, 3, 31, 9, 30));
        assertThat(BillingPeriod.nextCycle(anchor, end)).isEqualTo(3);
        assertThat(BillingPeriod.endOf(anchor, 3)).isEqualTo(LocalDateTime.of(2027, 4, 30, 9, 30));
        assertThat(BillingPeriod.nextCycle(anchor, LocalDateTime.of(2028, 1, 31, 9, 30)))
                .isEqualTo(13);
    }

    @Test
    @DisplayName("31일 시작 구독을 두 번 갱신하면 기간 끝이 2/28, 3/31이다")
    void renewsAcrossShortMonth() {
        fx.clock.setTo(Instant.parse("2027-01-31T00:30:00Z"));
        subscribe("fake-ok");
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(LocalDateTime.of(2027, 2, 28, 9, 30));

        fx.clock.setTo(Instant.parse("2027-02-28T00:30:00Z"));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(LocalDateTime.of(2027, 3, 31, 9, 30));

        fx.clock.setTo(Instant.parse("2027-03-31T00:30:00Z"));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().start).isEqualTo(LocalDateTime.of(2027, 3, 31, 9, 30));
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(LocalDateTime.of(2027, 4, 30, 9, 30));
        assertThat(fx.mapper.payments.values()).extracting(p -> p.sequenceNo).containsExactly(1, 2, 3);
    }

    // ---------------------------------------------------------------- 갱신

    @Test
    @DisplayName("갱신 성공: 조금 늦게 결제해도 직전 기간 끝에서 이어지고 새 주문 번호를 쓴다. 때가 안 된 구독은 두고 본다")
    void renewalSuccess() {
        subscribe("fake-ok");
        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(1);

        toFirstPeriodEnd();
        fx.clock.advance(Duration.ofSeconds(60));
        fx.cycle.runOnce();
        fx.cycle.runOnce();

        MySubscription mine = fx.service.view(MEMBER);
        assertThat(mine.status()).isEqualTo("ACTIVE");
        assertThat(mine.currentPeriodStart()).isEqualTo("2027-01-11T10:00:00+09:00");
        assertThat(mine.currentPeriodEnd()).isEqualTo("2027-02-11T10:00:00+09:00");
        assertThat(mine.benefitUntil()).isEqualTo(mine.currentPeriodEnd());
        assertThat(mine.nextBillingAt()).isEqualTo(mine.currentPeriodEnd());
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(fx.gateway.charges)
                .extracting(c -> c.orderId())
                .doesNotHaveDuplicates()
                .allMatch(id -> id.matches("[A-Za-z0-9_-]{6,64}"));
        assertThat(payment(1).status).isEqualTo("SUCCEEDED");
        // 기준일은 밀리지 않는다.
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(START);
        assertThat(fx.mapper.onlySubscription().anchorSequence).isZero();
    }

    @Test
    @DisplayName("설정 가격을 올려도 갱신은 마지막으로 승인된 금액을 청구한다")
    void renewalKeepsPaidAmount() {
        subscribe("fake-ok");
        toFirstPeriodEnd();

        fx.cycleWithAmount(1_990).runOnce();

        assertThat(fx.gateway.charges).extracting(c -> c.amount()).containsExactly(990, 990);
        assertThat(payment(1).amount).isEqualTo(990);
    }

    @Test
    @DisplayName("승인된 결제가 없는 구독의 갱신 금액은 설정값이다(환불한 결제는 보지 않는다)")
    void renewalWithoutPaidPaymentUsesPlanAmount() {
        subscribe("fake-ok");
        payment(0).status = "REFUNDED";
        toFirstPeriodEnd();

        fx.cycleWithAmount(1_990).runOnce();

        assertThat(payment(1).amount).isEqualTo(1_990);
    }

    @Test
    @DisplayName("갱신 금액은 승인된 회차가 여럿이면 가장 마지막 회차의 금액이다")
    void latestPaidAmountIsOfHighestSequence() {
        long subscription = subscriptionWithThreePaidAmounts();

        assertThat(fx.mapper.findLatestPaidAmount(subscription)).contains(1_200);
    }

    @Test
    @DisplayName("갱신 금액은 마지막 회차를 환불했으면 그 앞 승인 회차의 금액이다")
    void latestPaidAmountSkipsRefundedSequence() {
        long subscription = subscriptionWithThreePaidAmounts();
        fx.mapper.payments.values().stream().filter(p -> p.sequenceNo == 3).forEach(p -> p.status = "REFUNDED");

        assertThat(fx.mapper.findLatestPaidAmount(subscription)).contains(770);
    }

    /** 1회차 990, 2회차 770, 3회차 1,200. 삽입 순서에 기대지 않도록 3회차를 2회차보다 먼저 넣는다. */
    private long subscriptionWithThreePaidAmounts() {
        subscribe("fake-ok");
        long subscription = fx.mapper.onlySubscription().id;
        paid(subscription, 3, 1_200);
        paid(subscription, 2, 770);
        return subscription;
    }

    private void paid(long subscription, int sequenceNo, int amount) {
        String orderNo = "sub-paid-" + sequenceNo;
        LocalDateTime now = LocalDateTime.ofInstant(fx.clock.instant(), ClockConfig.KST);
        fx.mapper.insertPayment(subscription, sequenceNo, 1, orderNo, amount, now);
        assertThat(fx.mapper.succeed(orderNo, "key-" + sequenceNo, now, now)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 늦은 승인

    private void assertPeriod(LocalDateTime start, LocalDateTime end) {
        var sub = fx.mapper.onlySubscription();
        assertThat(sub.status).isEqualTo("ACTIVE");
        assertThat(sub.start).isEqualTo(start);
        assertThat(sub.end).isEqualTo(end);
        assertThat(sub.benefitUntil).isEqualTo(end);
        assertThat(sub.nextBillingAt).isEqualTo(end);
    }

    @Test
    @DisplayName("회원 탓이 아닌 실패로 10일 밀린 승인은 승인 시각부터 한 달이고 다음 갱신도 그 기준이다")
    void lateApprovalRestartsPeriod() {
        subscribe("fake-ok");
        toFirstPeriodEnd();
        fx.gateway.approveResult = new GatewayResult.Declined<>("INVALID_REQUEST", true);
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");

        fx.gateway.approveResult = null;
        fx.clock.advance(Duration.ofDays(10));
        fx.cycle.runOnce();

        LocalDateTime approved = FIRST_END.plusDays(10);
        assertPeriod(approved, approved.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(approved);
        assertThat(fx.mapper.onlySubscription().anchorSequence).isEqualTo(1);

        fx.clock.advance(Duration.between(approved, approved.plusMonths(1)).plusSeconds(60));
        fx.cycle.runOnce();

        assertPeriod(approved.plusMonths(1), approved.plusMonths(2));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(approved);
        assertThat(fx.mapper.payments.values())
                .filteredOn(p -> p.status.equals("SUCCEEDED"))
                .extracting(p -> p.sequenceNo)
                .containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("정상 흐름(기간 끝에 거절, 유예 안의 재시도 승인)은 직전 기간 끝에서 시작한다")
    void retryWithinGraceKeepsAnchor() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        fx.clock.advance(Duration.ofDays(1));
        fx.gateway.approveResult = approvedNow();
        fx.cycle.runOnce();

        assertPeriod(FIRST_END, FIRST_END.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(START);
    }

    @Test
    @DisplayName("유예가 끝나고 허용 시간 넘게 지난 PAST_DUE 승인은 승인 시각부터 다시 잡는다")
    void retryAfterGraceRestartsPeriod() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        fx.clock.advance(Duration.ofDays(3).plusHours(2));
        fx.gateway.approveResult = approvedNow();
        fx.cycle.runOnce();

        LocalDateTime approved = FIRST_END.plusDays(3).plusHours(2);
        assertPeriod(approved, approved.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(approved);
    }

    @ParameterizedTest(name = "혜택 끝 + 1시간 + {0}초 → 다시 잡음 {1}")
    @CsvSource({"0, false", "1, true"})
    @DisplayName("허용 시간 경계: 정확히 같으면 다시 잡지 않고 넘으면 다시 잡는다")
    void lateStartBoundary(long extraSeconds, boolean restarted) {
        subscribe("fake-ok");
        toFirstPeriodEnd();
        Duration late = Duration.ofHours(1).plusSeconds(extraSeconds);
        fx.clock.advance(late);
        fx.cycle.runOnce();

        LocalDateTime start = restarted ? FIRST_END.plus(late) : FIRST_END;
        assertPeriod(start, start.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(restarted ? start : START);
    }

    @Test
    @DisplayName("기간 끝 40일 뒤에야 처음 거절되고 하루 뒤 승인되면 승인 시각부터 한 달이고 다시 청구하지 않는다")
    void lateFirstDeclineRestartsPeriod() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.clock.advance(Duration.ofDays(40));
        fx.cycle.runOnce();
        // 뒤늦게 PAST_DUE가 돼도 카드를 고칠 유예는 새로 준다.
        assertThat(fx.mapper.onlySubscription().benefitUntil).isEqualTo(FIRST_END.plusDays(43));

        fx.clock.advance(Duration.ofDays(1));
        fx.gateway.approveResult = approvedNow();
        fx.cycle.runOnce();

        LocalDateTime approved = FIRST_END.plusDays(41);
        assertPeriod(approved, approved.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(approved);
        assertThat(fx.mapper.onlySubscription().nextBillingAt).isAfter(approved);
        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(3);
    }

    @ParameterizedTest(name = "첫 거절 = 기간 끝 + 1시간 + {0}초 → 다시 잡음 {1}")
    @CsvSource({"0, false", "1, true"})
    @DisplayName("끊긴 시간 경계: 첫 거절이 정확히 허용 시간만큼 늦으면 다시 잡지 않고 넘으면 다시 잡는다")
    void pastDueGapBoundary(long extraSeconds, boolean restarted) {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.clock.advance(Duration.ofHours(1).plusSeconds(extraSeconds));
        fx.cycle.runOnce();

        fx.clock.advance(Duration.ofDays(1));
        fx.gateway.approveResult = approvedNow();
        fx.cycle.runOnce();

        LocalDateTime approved = FIRST_END.plusDays(1).plusHours(1).plusSeconds(extraSeconds);
        LocalDateTime start = restarted ? approved : FIRST_END;
        assertPeriod(start, start.plusMonths(1));
        assertThat(fx.mapper.onlySubscription().anchor).isEqualTo(restarted ? approved : START);
    }

    private GatewayResult<ApprovedPayment> approvedNow() {
        return new GatewayResult.Success<>(new ApprovedPayment("pk_retry", fx.clock.instant()));
    }

    @Test
    @DisplayName("갱신 거절: PAST_DUE, 유예 3일 동안 PLUS, 1일 뒤 재시도. 유예가 지나면 FREE")
    void renewalDeclined() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        MySubscription mine = fx.service.view(MEMBER);
        assertThat(mine.status()).isEqualTo("PAST_DUE");
        assertThat(mine.tier()).isEqualTo("PLUS");
        assertThat(mine.benefitUntil()).isEqualTo("2027-01-14T10:00:00+09:00");
        assertThat(mine.nextBillingAt()).isEqualTo("2027-01-12T10:00:00+09:00");
        assertThat(mine.currentPeriodEnd()).isEqualTo("2027-01-11T10:00:00+09:00");
        assertThat(mine.refund().reason()).isEqualTo("NOT_ACTIVE");

        fx.clock.advance(Duration.ofDays(3));
        assertThat(fx.service.view(MEMBER).tier()).isEqualTo("FREE");
    }

    @Test
    @DisplayName("재시도 1차 거절은 첫 실패 + 3일, 2차 거절은 EXPIRED(PAYMENT_FAILED)와 빌링키 삭제")
    void retriesThenExpires() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        fx.clock.advance(Duration.ofDays(1).minusSeconds(1));
        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(2);

        fx.clock.advance(Duration.ofSeconds(1));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("PAST_DUE");
        assertThat(fx.mapper.onlySubscription().nextBillingAt).isEqualTo(FIRST_END.plusDays(3));

        fx.clock.advance(Duration.ofDays(2));
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("EXPIRED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("PAYMENT_FAILED");
        assertThat(fx.gateway.charges).hasSize(4);
        assertThat(fx.mapper.payments.values()).extracting(p -> p.sequenceNo).containsExactly(1, 2, 2, 2);
        assertThat(fx.mapper.payments.values()).extracting(p -> p.attemptNo).containsExactly(1, 1, 2, 3);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
        assertThat(fx.service.view(MEMBER).tier()).isEqualTo("FREE");
    }

    @Test
    @DisplayName("재시도 성공: ACTIVE로 돌아가고 기간은 원래 기간 끝에서 이어진다")
    void retrySucceeds() {
        subscribe("fake-ok");
        toFirstPeriodEnd();
        fx.gateway.approveResult = new GatewayResult.Declined<>("REJECT_CARD_PAYMENT");
        fx.cycle.runOnce();

        fx.gateway.approveResult = null;
        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();

        MySubscription mine = fx.service.view(MEMBER);
        assertThat(mine.status()).isEqualTo("ACTIVE");
        assertThat(mine.currentPeriodStart()).isEqualTo("2027-01-11T10:00:00+09:00");
        assertThat(mine.currentPeriodEnd()).isEqualTo("2027-02-11T10:00:00+09:00");
        assertThat(fx.mapper.onlySubscription().retryCount).isZero();
        assertThat(fx.mapper.onlySubscription().pastDueSince).isNull();
    }

    @Test
    @DisplayName("갱신 결과 불명: 구독은 그대로이고 맞추기 전에는 다시 청구하지 않는다. 기준 시간 전 행은 조회하지 않는다")
    void renewalUnknownThenDone() {
        subscribe("fake-renew-unknown");
        toFirstPeriodEnd();
        fx.cycle.runOnce();

        assertThat(payment(1).status).isEqualTo("UNKNOWN");
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(FIRST_END);

        fx.clock.advance(Duration.ofMinutes(5).minusSeconds(1));
        fx.cycle.runOnce();
        assertThat(fx.gateway.lookups).isEmpty();
        assertThat(fx.gateway.charges).hasSize(2);

        fx.clock.advance(Duration.ofSeconds(1));
        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(payment(1).status).isEqualTo("SUCCEEDED");
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(FIRST_END.plusMonths(1));
    }

    @Test
    @DisplayName("결제사 설정 문제로 갱신하지 못하면 상태를 두고 1시간 뒤에 다시 시도한다")
    void providerFaultDoesNotPunishMember() {
        subscribe("fake-ok");
        toFirstPeriodEnd();
        fx.gateway.approveResult = new GatewayResult.Declined<>("UNAUTHORIZED_KEY", true);
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");
        assertThat(fx.mapper.onlySubscription().nextBillingAt).isEqualTo(FIRST_END.plusHours(1));
        assertThat(payment(1).status).isEqualTo("FAILED");

        fx.gateway.approveResult = null;
        fx.clock.advance(Duration.ofHours(1));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(FIRST_END.plusMonths(1));
    }

    @Test
    @DisplayName("한 구독의 처리가 예외로 끝나도 다른 구독은 처리한다")
    void oneRowFailureDoesNotStopOthers(CapturedOutput output) {
        subscribe("fake-ok");
        fx.service.start(MEMBER + 1, "fake-ok", TERMS);
        fx.mapper.methods.values().iterator().next().cipher = "broken";
        toFirstPeriodEnd();

        fx.cycle.runOnce();

        assertThat(fx.gateway.charges).hasSize(3);
        // 복호화에 실패한 구독에는 결제 의도가 남지 않는다.
        assertThat(fx.mapper.payments).hasSize(3);
        assertThat(output.getAll()).contains("subscription cycle row failed. step=charge");
    }

    // ---------------------------------------------------------------- 만료

    @Test
    @DisplayName("해지 예약한 구독은 기간 끝에 EXPIRED(CANCELED)이고 청구하지 않는다")
    void canceledSubscriptionExpires() {
        subscribe("fake-ok");
        fx.service.cancel(MEMBER);
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");

        toFirstPeriodEnd();
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("EXPIRED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("CANCELED");
        assertThat(fx.mapper.onlySubscription().benefitUntil).isEqualTo(FIRST_END);
        assertThat(fx.gateway.charges).hasSize(1);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    @Test
    @DisplayName("주기 처리가 늦어도 기간이 지난 해지 예약 구독은 새로 시작할 때 정리한다")
    void restartEndsLapsedSubscription() {
        subscribe("fake-ok");
        fx.service.cancel(MEMBER);
        assertCode(() -> subscribe("fake-ok"), ErrorCode.SUBSCRIPTION_ALREADY_EXISTS);

        toFirstPeriodEnd();
        subscribe("fake-ok");

        assertThat(fx.mapper.subscriptions.values()).extracting(s -> s.status).containsExactly("EXPIRED", "ACTIVE");
        assertThat(fx.mapper.methods.values())
                .extracting(m -> m.customerKey)
                .containsOnly(fx.service.billingAuth(MEMBER).customerKey());
        assertThat(fx.mapper.methods.values())
                .extracting(m -> m.deleteRequestedAt != null)
                .containsExactly(true, false);
    }

    @Test
    @DisplayName("PAST_DUE에서 해지하면 재시도를 멈추고 즉시 EXPIRED(CANCELED), 해지 취소는 409")
    void cancelWhilePastDue() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        assertCode(() -> fx.service.resume(MEMBER), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);

        MySubscription mine = fx.service.cancel(MEMBER);

        assertThat(mine.status()).isEqualTo("EXPIRED");
        assertThat(mine.tier()).isEqualTo("FREE");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("CANCELED");
        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    // ---------------------------------------------------------------- 맞추기

    @Test
    @DisplayName("첫 결제 결과 불명: DONE이면 ACTIVE, 기간은 승인 시각부터")
    void pendingBecomesActive() {
        subscribe("fake-pay-unknown");
        fx.gateway.findResult = found("DONE");
        fx.clock.advance(Duration.ofMinutes(5));

        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");
        assertThat(fx.mapper.onlySubscription().end).isEqualTo(FIRST_END);
        assertThat(fx.mapper.onlyPayment().paymentKey).isEqualTo("pk_found");
    }

    @Test
    @DisplayName("첫 결제 결과 불명: 주문이 없으면 FAILED이고 다시 구독할 수 있다")
    void pendingBecomesFailed() {
        subscribe("fake-pay-unknown");
        fx.clock.advance(Duration.ofMinutes(5));

        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("FAILED");
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
        subscribe("fake-ok");
    }

    @Test
    @DisplayName("결과 불명 결제가 CANCELED면 환불 완료로 적는다")
    void pendingCanceled() {
        subscribe("fake-pay-unknown");
        fx.gateway.findResult = found("CANCELED");
        fx.clock.advance(Duration.ofMinutes(5));

        fx.cycle.runOnce();

        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("EXPIRED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("REFUNDED");
    }

    @Test
    @DisplayName("조회도 결과 불명이면 그대로 두고 다음에 다시 보며, 하루가 지나면 ERROR")
    void stillUnknown(CapturedOutput output) {
        subscribe("fake-pay-unknown");
        fx.gateway.findResult = timeout();
        fx.clock.advance(Duration.ofMinutes(5));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("UNKNOWN");
        assertThat(output.getAll()).doesNotContain("still unresolved");

        // 임대가 남아 있는 동안은 다시 조회하지 않는다.
        fx.cycle.runOnce();
        assertThat(fx.gateway.lookups).hasSize(1);

        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();
        assertThat(fx.gateway.lookups).hasSize(2);
        assertThat(output.getAll()).contains("still unresolved");
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("끝난 구독(탈퇴)의 결제가 DONE이면 전액 취소한다")
    void endedSubscriptionIsRefunded() {
        subscribe("fake-pay-unknown");
        new SubscriptionWithdrawal(fx.mapper).record(MEMBER, START);
        fx.gateway.findResult = found("DONE");
        fx.gateway.cancelResult = new GatewayResult.Success<>(null);
        fx.clock.advance(Duration.ofMinutes(5));

        fx.cycle.runOnce();

        assertThat(fx.gateway.cancels).containsExactly("autorefund-" + fx.mapper.onlyPayment().orderNo + "-1");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("WITHDRAWN");
    }

    @Test
    @DisplayName("결제 중 탈퇴: 승인돼도 SUCCEEDED로 두지 않고 맞추기가 환불한다")
    void approvedAfterWithdrawalIsRefunded() {
        subscribe("fake-ok");
        toFirstPeriodEnd();
        fx.gateway.approveResult = timeout();
        fx.cycle.runOnce();
        new SubscriptionWithdrawal(fx.mapper).record(MEMBER, FIRST_END);

        fx.ledger.approved(
                MEMBER,
                fx.mapper.onlySubscription().id,
                payment(1).orderNo,
                2,
                new com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment("pk_late", null));
        assertThat(payment(1).status).isEqualTo("UNKNOWN");

        fx.gateway.findResult = found("DONE");
        fx.gateway.cancelResult = new GatewayResult.Success<>(null);
        fx.clock.advance(Duration.ofMinutes(5));
        fx.cycle.runOnce();

        assertThat(payment(1).status).isEqualTo("REFUNDED");
        assertThat(payment(0).status).isEqualTo("SUCCEEDED");
    }

    @Test
    @DisplayName("결제 행이 없는 오래된 PENDING은 FAILED로 끝내고 저장된 빌링키를 지운다")
    void stalePendingWithoutPayment() {
        subscribe("fake-pay-unknown");
        fx.mapper.payments.clear();
        fx.clock.advance(Duration.ofMinutes(5).minusSeconds(1));
        fx.cycle.runOnce();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("PENDING");

        fx.clock.advance(Duration.ofSeconds(1));
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    @Test
    @DisplayName("REFUNDING: 조회가 CANCELED면 환불 완료, DONE이면 ACTIVE로 되돌린다")
    void reconcilesRefunding() {
        subscribe("fake-refund-unknown");
        fx.service.refund(MEMBER);
        fx.cycle.runOnce();
        assertThat(fx.gateway.lookups).isEmpty();

        fx.clock.advance(Duration.ofMinutes(5));
        fx.cycle.runOnce();
        // 가짜 결제사의 결제는 여전히 DONE이다.
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");
        assertThat(fx.mapper.onlyPayment().refundRequestedAt).isNull();
        assertThat(fx.service.view(MEMBER).tier()).isEqualTo("PLUS");

        fx.service.refund(MEMBER);
        fx.gateway.findResult = found("CANCELED");
        fx.clock.advance(Duration.ofMinutes(5));
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("EXPIRED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("REFUNDED");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    // ---------------------------------------------------------------- 빌링키 삭제

    @Test
    @DisplayName("빌링키 삭제: 장애는 횟수를 세지 않고 임대 뒤 다시, 성공하면 암호문을 지운다")
    void deletionRetries() {
        subscribe("fake-ok");
        fx.service.refund(MEMBER);
        fx.gateway.deleteResult = timeout();
        fx.cycle.runOnce();
        fx.cycle.runOnce();
        assertThat(fx.gateway.deletedKeys).hasSize(1);

        fx.gateway.deleteResult = null;
        fx.clock.advance(Duration.ofMinutes(3));
        fx.cycle.runOnce();

        assertThat(fx.mapper.methods.values()).singleElement().satisfies(m -> {
            assertThat(m.cipher).isNull();
            assertThat(m.deletedAt).isNotNull();
            assertThat(m.deleteAttempts).isZero();
        });
    }

    /** 환불로 삭제 필요 표시가 생긴 구독에서, 결과를 하나씩 바꿔 가며 임대 간격으로 실행한다. */
    private void deleteRuns(List<GatewayResult<Void>> results) {
        for (GatewayResult<Void> result : results) {
            fx.gateway.deleteResult = result;
            fx.cycle.runOnce();
            fx.clock.advance(Duration.ofMinutes(3));
        }
    }

    private void assertNotDeleted(int attempts) {
        assertThat(fx.mapper.methods.values()).singleElement().satisfies(m -> {
            assertThat(m.deleteAttempts).isEqualTo(attempts);
            assertThat(m.deletedAt).isNull();
            assertThat(m.cipher).isNotNull();
        });
    }

    @Test
    @DisplayName("빌링키 삭제가 장애로 6번 실패해도 횟수는 0이고 계속 시도한다")
    void deletionOutageIsNotCounted(CapturedOutput output) {
        subscribe("fake-ok");
        fx.service.refund(MEMBER);

        deleteRuns(Collections.nCopies(6, timeout()));

        assertThat(fx.gateway.deletedKeys).hasSize(6);
        assertNotDeleted(0);
        assertThat(output.getAll()).doesNotContain("gave up", "still unresolved");

        deleteRuns(Collections.singletonList(null));
        assertThat(fx.gateway.deletedKeys).hasSize(7);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    @Test
    @DisplayName("빌링키 삭제의 확정 거절은 5번 뒤에 ERROR와 함께 그만둔다")
    void deletionGivesUp(CapturedOutput output) {
        subscribe("fake-ok");
        fx.service.refund(MEMBER);

        deleteRuns(Collections.nCopies(7, new GatewayResult.Declined<>("UNAUTHORIZED_KEY", true)));

        assertThat(fx.gateway.deletedKeys).hasSize(5);
        assertNotDeleted(5);
        assertThat(output.getAll()).contains("billing key deletion gave up").doesNotContain("fake_billing");
    }

    @Test
    @DisplayName("장애와 거절이 섞이면 거절·장애가 아닌 결과 불명·복호화 실패만 센다")
    void deletionCountsOnlyNonOutage() {
        subscribe("fake-ok");
        fx.service.refund(MEMBER);

        deleteRuns(List.of(
                timeout(),
                new GatewayResult.Declined<>("SOMETHING_ELSE"),
                timeout(),
                new GatewayResult.Unknown<>("HTTP_409", false),
                timeout()));
        assertNotDeleted(2);

        fx.mapper.methods.values().iterator().next().cipher = "broken";
        deleteRuns(Collections.singletonList(null));
        assertNotDeleted(3);
        assertThat(fx.gateway.deletedKeys).hasSize(5);
    }

    @Test
    @DisplayName("삭제 요청이 하루를 넘도록 끝나지 않으면 시도하는 실행마다 ERROR")
    void overdueDeletionIsReported(CapturedOutput output) {
        subscribe("fake-ok");
        fx.service.refund(MEMBER);
        deleteRuns(Collections.singletonList(timeout()));
        assertThat(output.getAll()).doesNotContain("still unresolved");

        fx.clock.advance(Duration.ofDays(1));
        deleteRuns(Collections.nCopies(2, timeout()));

        assertThat(output.getAll().split("still unresolved. kind=billing-key-deletion", -1))
                .hasSize(3);
    }

    // ---------------------------------------------------------------- 카드 변경·결제 내역

    @Test
    @DisplayName("카드 변경: 새 빌링키로 바꾸고 옛 키에 삭제 표시, 결제하지 않으며 PAST_DUE는 다음 재시도에 새 카드를 쓴다")
    void changeCard() {
        subscribe("fake-renew-decline");
        toFirstPeriodEnd();
        fx.cycle.runOnce();
        String old = fx.gateway.charges.getLast().billingKey();

        MySubscription mine = fx.service.changeCard(MEMBER, "fake-ok");

        assertThat(mine.status()).isEqualTo("PAST_DUE");
        assertThat(mine.card().last4()).isEqualTo("789*");
        assertThat(fx.gateway.charges).hasSize(2);
        assertThat(fx.mapper.methods.values())
                .extracting(m -> m.deleteRequestedAt != null)
                .containsExactly(true, false);
        assertThat(fx.mapper.methods.values())
                .extracting(m -> m.customerKey)
                .containsOnly(fx.mapper.methods.values().iterator().next().customerKey);

        fx.clock.advance(Duration.ofDays(1));
        fx.cycle.runOnce();

        assertThat(fx.gateway.charges.getLast().billingKey()).isNotEqualTo(old);
        assertThat(fx.gateway.deletedKeys).containsExactly(old);
        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("카드 변경 거절·결과 불명·설정 문제는 기존 카드를 유지하고, 상태가 아니면 404·409")
    void changeCardFailures() {
        assertCode(() -> fx.service.changeCard(MEMBER, "fake-ok"), ErrorCode.SUBSCRIPTION_NOT_FOUND);
        subscribe("fake-ok");

        assertCode(() -> fx.service.changeCard(MEMBER, "fake-issue-decline"), ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
        assertCode(
                () -> fx.service.changeCard(MEMBER, "fake-issue-unknown"), ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        fx.gateway.issueResult = new GatewayResult.Declined<>("FORBIDDEN_REQUEST", true);
        assertCode(() -> fx.service.changeCard(MEMBER, "fake-ok"), ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        fx.gateway.issueResult = null;
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deleteRequestedAt).isNull());

        fx.service.start(MEMBER + 1, "fake-pay-unknown", TERMS);
        assertCode(() -> fx.service.changeCard(MEMBER + 1, "fake-ok"), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
    }

    @Test
    @DisplayName("결제 내역: 모든 구독의 결제를 최신순 24건, 진행 중은 PROCESSING, 내부 식별자 없음")
    void paymentHistory() {
        assertThat(fx.service.payments(MEMBER).payments()).isEmpty();
        subscribe("fake-ok");
        fx.service.refund(MEMBER);
        fx.clock.advance(Duration.ofMinutes(1));
        assertCode(() -> subscribe("fake-pay-decline"), ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
        fx.clock.advance(Duration.ofMinutes(1));
        subscribe("fake-pay-unknown");
        fx.service.start(MEMBER + 1, "fake-ok", TERMS);

        var payments = fx.service.payments(MEMBER).payments();

        assertThat(payments).extracting(p -> p.status()).containsExactly("PROCESSING", "FAILED", "REFUNDED");
        assertThat(payments.getLast().sequence()).isEqualTo(1);
        assertThat(payments.getLast().amount()).isEqualTo(990);
        assertThat(payments.getLast().requestedAt()).isEqualTo("2026-12-11T10:00:00+09:00");
        assertThat(payments.getLast().approvedAt()).isEqualTo("2026-12-11T10:00:00+09:00");
        assertThat(payments.getLast().refundedAt()).isEqualTo("2026-12-11T10:00:00+09:00");
        assertThat(payments.getFirst().approvedAt()).isNull();

        for (int i = 0; i < 30; i++) {
            fx.mapper.insertPayment(fx.mapper.onlySubscription().id, 100 + i, 1, "extra-" + i, 990, START.plusDays(i));
        }
        assertThat(fx.service.payments(MEMBER).payments()).hasSize(24);
    }

    // ---------------------------------------------------------------- 보완

    @Test
    @DisplayName("빌링키 발급 뒤 저장이 실패하면 발급한 키를 지우고 구독을 FAILED로 끝낸다")
    void compensatesAfterIssue() {
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")));

        assertThatThrownBy(() -> subscribe("fake-ok")).hasMessage("db down");

        assertThat(fx.gateway.deletedKeys).hasSize(1);
        assertThat(fx.gateway.charges).isEmpty();
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
        subscribe("fake-ok");
    }

    @Test
    @DisplayName("보상마저 실패하면 PENDING이 남고 주기 처리가 정리한다")
    void compensationFailureIsReconciled() {
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")))
                .thenThrow(new IllegalStateException("db down"))
                .thenThrow(new IllegalStateException("still down"))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")));

        assertThatThrownBy(() -> subscribe("fake-ok")).hasMessage("db down");
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("PENDING");

        fx.clock.advance(Duration.ofMinutes(5));
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("설정 문제 거절은 시작·환불에서 503이고 청구·환불되지 않은 상태로 남는다")
    void providerFaultOnRequests() {
        fx.gateway.approveResult = new GatewayResult.Declined<>("UNAUTHORIZED_KEY", true);
        assertCode(() -> subscribe("fake-ok"), ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");

        fx.gateway.approveResult = null;
        subscribe("fake-ok");
        fx.gateway.cancelResult = new GatewayResult.Declined<>("FORBIDDEN_REQUEST", true);
        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);
        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("유료분 호출이 환불 뒤에 끝나면 ERROR를 남긴다")
    void paidUsageAfterRefundIsLogged(CapturedOutput output) {
        subscribe("fake-ok");
        var usage = fx.benefits.beginPaidUsage(MEMBER).orElseThrow();
        fx.clock.advance(Duration.ofMinutes(3));
        fx.service.refund(MEMBER);

        usage.confirm();

        assertThat(output.getAll()).contains("paid usage finished after refund");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
    }
}
