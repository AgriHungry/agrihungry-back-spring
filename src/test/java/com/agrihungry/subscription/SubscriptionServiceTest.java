package com.agrihungry.subscription;

import static com.agrihungry.subscription.support.SubscriptionFixture.MEMBER;
import static com.agrihungry.subscription.support.SubscriptionFixture.TERMS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.RateLimitExceededException;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.service.SubscriptionWithdrawal;
import com.agrihungry.subscription.support.SubscriptionFixture;
import io.swagger.v3.core.converter.ModelConverters;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;

/** 구독 흐름(메모리 매퍼 + 가짜 결제사). SQL·잠금·동시성은 {@code SubscriptionIntegrationTest}가 실제 MySQL로 본다. */
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionServiceTest {

    private final SubscriptionFixture fx = new SubscriptionFixture();

    private static void assertCode(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    // ---------------------------------------------------------------- 요청 제한

    private void assertLimited(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(RateLimitExceededException.class, e -> {
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
            assertThat(e.getRetryAfterSeconds()).isBetween(1L, 600L);
        });
    }

    private void declinedStarts(int times) {
        for (int i = 0; i < times; i++) {
            assertCode(
                    () -> fx.service.start(MEMBER, "fake-issue-decline", TERMS),
                    ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
        }
    }

    @Test
    @DisplayName("11번째 시작 요청은 429이고 결제사를 부르지 않으며 행을 남기지 않는다. 10분 뒤에는 다시 된다")
    void startIsRateLimited() {
        fx.gateway.issueResult = new GatewayResult.Declined<>("NOT_FOUND_BILLING");
        declinedStarts(10);
        int consents = fx.mapper.consents.size();
        int subscriptions = fx.mapper.subscriptions.size();
        int methods = fx.mapper.methods.size();
        fx.gateway.issueResult = null;

        assertLimited(fx::subscribe);

        assertThat(fx.gateway.charges).isEmpty();
        assertThat(fx.mapper.consents).hasSize(consents);
        assertThat(fx.mapper.subscriptions).hasSize(subscriptions);
        assertThat(fx.mapper.methods).hasSize(methods);
        fx.clock.advance(Duration.ofMinutes(10));
        fx.subscribe();
        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("시작과 카드 변경은 한도를 함께 쓰고 다른 회원에게는 영향이 없다")
    void startAndCardChangeShareLimit() {
        fx.subscribe();
        for (int i = 0; i < 9; i++) {
            fx.service.changeCard(MEMBER, "fake-ok");
        }
        int methods = fx.mapper.methods.size();
        fx.gateway.issueResult = new GatewayResult.Declined<>("NOT_FOUND_BILLING");

        // 결제사를 불렀다면 429가 아니라 거절이 된다.
        assertLimited(() -> fx.service.changeCard(MEMBER, "fake-ok"));
        assertLimited(fx::subscribe);

        assertThat(fx.mapper.methods).hasSize(methods);
        assertCode(() -> fx.service.start(MEMBER + 1, "fake-ok", TERMS), ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
        fx.gateway.issueResult = null;
        fx.clock.advance(Duration.ofMinutes(10));
        assertThat(fx.service.changeCard(MEMBER, "fake-ok").status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("요청 제한 저장소를 쓸 수 없으면 503이고 결제사를 부르거나 행을 만들지 않는다")
    void rateLimitStoreUnavailable() {
        doThrow(new QueryTimeoutException("down")).when(fx.redis).execute(any(), anyList(), any(Object[].class));

        assertCode(fx::subscribe, ErrorCode.AUTH_STATE_UNAVAILABLE);
        assertCode(() -> fx.service.changeCard(MEMBER, "fake-ok"), ErrorCode.AUTH_STATE_UNAVAILABLE);

        assertThat(fx.mapper.consents).isEmpty();
        assertThat(fx.mapper.methods).isEmpty();
        assertThat(fx.gateway.charges).isEmpty();
    }

    /** 저장 본문(두 번째 잠금)에서 실패시킨다. 첫 번째 잠금은 customerKey 트랜잭션, 세 번째부터는 뒤처리다. */
    private QueryTimeoutException failCardChangeBody() {
        fx.subscribe();
        QueryTimeoutException failure = new QueryTimeoutException("body");
        Optional<MemberLock> active = Optional.of(new MemberLock("ACTIVE", "n"));
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(active)
                .thenThrow(failure)
                .thenReturn(active);
        return failure;
    }

    @Test
    @DisplayName("카드 변경: 저장 본문에서 실패하면 새 빌링키를 지우고 원래 예외를 던진다")
    void cardChangeBodyFailureDeletesNewKey(CapturedOutput output) {
        QueryTimeoutException failure = failCardChangeBody();
        int methods = fx.mapper.methods.size();

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).hasSize(1);
        assertThat(fx.mapper.methods).hasSize(methods);
        assertThat(output).doesNotContain("new billing key not deleted");
    }

    static Stream<Arguments> failedDeletions() {
        return Stream.of(
                Arguments.of(new GatewayResult.Declined<Void>("FORBIDDEN_REQUEST", true), "DECLINED:FORBIDDEN_REQUEST"),
                Arguments.of(new GatewayResult.Unknown<Void>("HTTP_500"), "UNKNOWN:HTTP_500"));
    }

    @ParameterizedTest
    @MethodSource("failedDeletions")
    @DisplayName("카드 변경: 새 빌링키 삭제가 실패 결과를 돌려주면 ERROR를 남기고 삭제 표시 행을 만들어 주기 처리가 지운다")
    void cardChangeFailedDeletionIsRetried(GatewayResult<Void> result, String logged, CapturedOutput output) {
        QueryTimeoutException failure = failCardChangeBody();
        long current = fx.mapper.onlySubscription().billingMethodId;
        fx.gateway.deleteResult = result;

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        String newKey = fx.gateway.deletedKeys.getFirst();
        assertThat(output)
                .containsPattern("ERROR .*new billing key not deleted\\. memberId=" + MEMBER + " result=" + logged)
                .doesNotContain(newKey);
        assertThat(fx.mapper.onlySubscription().billingMethodId).isEqualTo(current);
        assertThat(fx.mapper.methods.values())
                .filteredOn(m -> m.deleteRequestedAt != null)
                .singleElement()
                .satisfies(m -> assertThat(fx.cipher.decrypt(MEMBER, m.cipher)).isEqualTo(newKey));

        fx.gateway.deleteResult = null;
        fx.cycle.runOnce();

        assertThat(fx.gateway.deletedKeys).containsExactly(newKey, newKey);
        assertThat(fx.mapper.methods.get(current).deletedAt).isNull();
    }

    @Test
    @DisplayName("카드 변경: 삭제도 재시도 예약도 실패하면 수동 삭제 ERROR를 남기고 원래 예외를 던진다")
    void cardChangeDeletionCannotBeScheduled(CapturedOutput output) {
        fx.subscribe();
        QueryTimeoutException failure = new QueryTimeoutException("body");
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")))
                .thenThrow(failure);
        fx.gateway.deleteResult = new GatewayResult.Unknown<>("HTTP_500");

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(output)
                .containsPattern("ERROR .*deletion not scheduled.*memberId=" + MEMBER)
                .doesNotContain(fx.gateway.deletedKeys.getFirst());
    }

    /**
     * 저장 트랜잭션(카드 변경·구독 시작 모두 두 번째 커밋)의 커밋만 실패시킨다.
     *
     * @param onFailure 실패하는 순간 저장소에 일어난 일(롤백 흉내)
     */
    private TransactionSystemException failSecondCommit(Runnable onFailure) {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        TransactionSystemException failure = new TransactionSystemException("commit response lost");
        doNothing()
                .doAnswer(call -> {
                    onFailure.run();
                    throw failure;
                })
                .doNothing()
                .when(manager)
                .commit(any());
        fx.tx.setTransactionManager(manager);
        return failure;
    }

    @Test
    @DisplayName("카드 변경: 커밋 결과를 모르지만 다시 읽어 저장돼 있으면 새 빌링키를 둔다")
    void cardChangeCommittedKeepsNewKey(CapturedOutput output) {
        fx.subscribe();
        long before = fx.mapper.onlySubscription().billingMethodId;
        TransactionSystemException failure = failSecondCommit(() -> {});

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).isEmpty();
        assertThat(fx.mapper.onlySubscription().billingMethodId).isNotEqualTo(before);
        assertThat(output).contains("new billing key kept. memberId=" + MEMBER);
    }

    @Test
    @DisplayName("카드 변경: 커밋 뒤 주기 처리가 이미 그 키를 지웠어도 저장된 것으로 본다")
    void cardChangeCommittedAndAlreadyDeleted() {
        fx.subscribe();
        TransactionSystemException failure = failSecondCommit(() -> {
            var method = fx.mapper.methods.get(fx.mapper.onlySubscription().billingMethodId);
            method.cipher = null;
            method.deletedAt = method.deleteRequestedAt = fx.mapper.onlyPayment().approvedAt;
        });

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).isEmpty();
    }

    @Test
    @DisplayName("카드 변경: 커밋 결과를 모르고 다시 읽어 저장돼 있지 않으면 새 빌링키를 지운다")
    void cardChangeRolledBackDeletesNewKey(CapturedOutput output) {
        fx.subscribe();
        var methods = Set.copyOf(fx.mapper.methods.keySet());
        TransactionSystemException failure =
                failSecondCommit(() -> fx.mapper.methods.keySet().retainAll(methods));

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).hasSize(1);
        assertThat(fx.mapper.methods.keySet()).isEqualTo(methods);
        assertThat(output).contains("card change not committed").doesNotContain(fx.gateway.deletedKeys.getFirst());
    }

    @Test
    @DisplayName("카드 변경: 롤백이 확인됐는데 삭제 결과를 모르면 삭제 표시 행을 만든다")
    void cardChangeRolledBackAndDeletionUnknown() {
        fx.subscribe();
        var methods = Set.copyOf(fx.mapper.methods.keySet());
        TransactionSystemException failure =
                failSecondCommit(() -> fx.mapper.methods.keySet().retainAll(methods));
        fx.gateway.deleteResult = new GatewayResult.Unknown<>("HTTP_500");

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.mapper.methods.values())
                .filteredOn(m -> !methods.contains(m.id))
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.deleteRequestedAt).isNotNull();
                    assertThat(fx.cipher.decrypt(MEMBER, m.cipher)).isEqualTo(fx.gateway.deletedKeys.getFirst());
                });
    }

    @Test
    @DisplayName("카드 변경: 커밋 결과를 확인하지 못하면 새 빌링키를 두고 수동 확인 ERROR를 남긴다")
    void cardChangeCommitUnconfirmedKeepsNewKey(CapturedOutput output) {
        fx.subscribe();
        TransactionSystemException failure = failSecondCommit(() -> {});
        Optional<MemberLock> active = Optional.of(new MemberLock("ACTIVE", "n"));
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(active)
                .thenReturn(active)
                .thenThrow(new QueryTimeoutException("still locked"));

        assertThatThrownBy(() -> fx.service.changeCard(MEMBER, "fake-ok")).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).isEmpty();
        assertThat(output)
                .containsPattern("ERROR .*commit outcome unconfirmed.*memberId=" + MEMBER)
                .doesNotContain("fake_billing");
    }

    @Test
    @DisplayName("카드 변경이 성공하면 새 빌링키를 지우지 않고 이전 결제 수단에만 삭제 표시를 한다")
    void cardChangeSuccessKeepsNewKey() {
        fx.subscribe();
        long before = fx.mapper.onlySubscription().billingMethodId;

        fx.service.changeCard(MEMBER, "fake-ok");

        long after = fx.mapper.onlySubscription().billingMethodId;
        assertThat(after).isNotEqualTo(before);
        assertThat(fx.mapper.methods.get(after).deleteRequestedAt).isNull();
        assertThat(fx.mapper.methods.get(before).deleteRequestedAt).isNotNull();
        assertThat(fx.gateway.deletedKeys).isEmpty();
    }

    // ---------------------------------------------------------------- 시작 실패 뒤처리

    /** 저장 본문(두 번째 잠금)에서 실패시킨다. 첫 번째 잠금은 자리 잡기, 세 번째부터는 뒤처리다. */
    private QueryTimeoutException failStartBody() {
        QueryTimeoutException failure = new QueryTimeoutException("body");
        Optional<MemberLock> active = Optional.of(new MemberLock("ACTIVE", "n"));
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(active)
                .thenThrow(failure)
                .thenReturn(active);
        return failure;
    }

    /** 저장 트랜잭션이 쓴 것을 지운다(롤백 흉내). 자리 잡기에서 만든 빈 결제 수단 행은 남는다. */
    private void rollBackStartStore() {
        fx.mapper.methods.values().forEach(m -> m.cipher = m.issuerCode = m.last4 = null);
        fx.mapper.payments.clear();
        fx.mapper.onlySubscription().billingMethodId = null;
    }

    /** 새 키를 담은 행이 하나뿐이고 삭제 표시가 있으며, 주기 처리가 그 키를 지운다. */
    private void assertDeletionScheduledOnce(String newKey) {
        assertThat(fx.mapper.methods.values())
                .filteredOn(m -> m.cipher != null)
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.deleteRequestedAt).isNotNull();
                    assertThat(fx.cipher.decrypt(MEMBER, m.cipher)).isEqualTo(newKey);
                });
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");

        fx.gateway.deleteResult = null;
        fx.cycle.runOnce();

        assertThat(fx.gateway.deletedKeys).containsExactly(newKey, newKey);
        assertThat(fx.mapper.methods.values()).extracting(m -> m.cipher).containsOnlyNulls();
    }

    private static void assertDeletionLogged(CapturedOutput output, String logged, String newKey) {
        assertThat(output)
                .containsPattern("ERROR .*new billing key not deleted\\. memberId=" + MEMBER + " result=" + logged)
                .doesNotContain("deletion not scheduled")
                .doesNotContain(newKey)
                .doesNotContain("v1:");
    }

    @ParameterizedTest
    @MethodSource("failedDeletions")
    @DisplayName("시작: 저장 본문에서 실패하고 삭제도 실패하면 ERROR를 남기고 삭제 표시 행을 만들며 원래 예외를 던진다")
    void startBodyFailureDeletionIsRetried(GatewayResult<Void> result, String logged, CapturedOutput output) {
        QueryTimeoutException failure = failStartBody();
        fx.gateway.deleteResult = result;

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        String newKey = fx.gateway.deletedKeys.getFirst();
        assertDeletionLogged(output, logged, newKey);
        assertDeletionScheduledOnce(newKey);
    }

    @ParameterizedTest
    @MethodSource("failedDeletions")
    @DisplayName("시작: 커밋이 실패했지만 저장돼 있으면 삭제 실패 때 그 행에만 표시한다(행을 더 만들지 않는다)")
    void startCommittedDeletionIsRetried(GatewayResult<Void> result, String logged, CapturedOutput output) {
        TransactionSystemException failure = failSecondCommit(() -> {});
        fx.gateway.deleteResult = result;

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        String newKey = fx.gateway.deletedKeys.getFirst();
        assertDeletionLogged(output, logged, newKey);
        assertThat(fx.mapper.methods).hasSize(1);
        assertDeletionScheduledOnce(newKey);
    }

    @ParameterizedTest
    @MethodSource("failedDeletions")
    @DisplayName("시작: 커밋이 실패해 롤백됐으면 삭제 실패 때 삭제 표시 행을 만든다")
    void startRolledBackDeletionIsRetried(GatewayResult<Void> result, String logged, CapturedOutput output) {
        TransactionSystemException failure = failSecondCommit(this::rollBackStartStore);
        fx.gateway.deleteResult = result;

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        String newKey = fx.gateway.deletedKeys.getFirst();
        assertDeletionLogged(output, logged, newKey);
        assertThat(fx.mapper.methods).hasSize(2);
        assertDeletionScheduledOnce(newKey);
    }

    @Test
    @DisplayName("시작: 삭제도 재시도 예약도 실패하면 수동 삭제 ERROR를 남기고 구독은 FAILED로 끝내며 원래 예외를 던진다")
    void startDeletionCannotBeScheduled(CapturedOutput output) {
        QueryTimeoutException failure = new QueryTimeoutException("body");
        Optional<MemberLock> active = Optional.of(new MemberLock("ACTIVE", "n"));
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(active)
                .thenThrow(failure)
                .thenThrow(new QueryTimeoutException("schedule"))
                .thenReturn(active);
        fx.gateway.deleteResult = new GatewayResult.Unknown<>("HTTP_500");

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        assertThat(output)
                .containsPattern("ERROR .*deletion not scheduled.*memberId=" + MEMBER)
                .doesNotContain(fx.gateway.deletedKeys.getFirst());
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("시작: 저장 본문에서 실패해도 삭제가 성공하면 재시도를 예약하지 않는다")
    void startBodyFailureDeleted(CapturedOutput output) {
        QueryTimeoutException failure = failStartBody();

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).hasSize(1);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.cipher).isNull());
        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
        assertThat(output).doesNotContain("new billing key not deleted");
    }

    @Test
    @DisplayName("시작: 커밋이 실패해 롤백됐고 삭제가 성공하면 행을 만들지 않는다")
    void startRolledBackDeleted(CapturedOutput output) {
        TransactionSystemException failure = failSecondCommit(this::rollBackStartStore);

        assertThatThrownBy(fx::subscribe).isSameAs(failure);

        assertThat(fx.gateway.deletedKeys).hasSize(1);
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.cipher).isNull());
        assertThat(output).doesNotContain("new billing key not deleted");
    }

    @Test
    @DisplayName("customerKey는 회원마다 하나이고 구독을 시작해도 같다")
    void customerKeyIsStable() {
        String key = fx.service.billingAuth(MEMBER).customerKey();

        assertThat(key).matches("[A-Za-z0-9_=.@-]{22,64}");
        assertThat(fx.service.billingAuth(MEMBER).customerKey()).isEqualTo(key);
        fx.subscribe();
        assertThat(fx.mapper.methods.values()).extracting(m -> m.customerKey).containsOnly(key);
    }

    @Test
    @DisplayName("시작 성공: ACTIVE·PLUS, 기간은 승인 시각부터 한 달, 빌링키는 암호화, 동의 한 건")
    void startSuccess() {
        MySubscription mine = fx.service.start(MEMBER, "fake-ok", TERMS);

        assertThat(mine.tier()).isEqualTo("PLUS");
        assertThat(mine.status()).isEqualTo("ACTIVE");
        assertThat(mine.currentPeriodStart()).isEqualTo("2026-12-11T10:00:00+09:00");
        assertThat(mine.currentPeriodEnd()).isEqualTo("2027-01-11T10:00:00+09:00");
        assertThat(mine.benefitUntil()).isEqualTo(mine.currentPeriodEnd());
        assertThat(mine.nextBillingAt()).isEqualTo(mine.currentPeriodEnd());
        assertThat(mine.card().last4()).isEqualTo("789*");
        assertThat(mine.refund().available()).isTrue();
        assertThat(mine.refund().deadline()).isEqualTo("2026-12-18T10:00:00+09:00");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("SUCCEEDED");
        assertThat(fx.mapper.onlyPayment().amount).isEqualTo(990);
        assertThat(fx.mapper.onlyPayment().orderNo).matches("[A-Za-z0-9_=-]{6,64}");
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.cipher).startsWith("v1:").doesNotContain("fake_billing"));
        assertThat(fx.mapper.consents).containsExactly(MEMBER + ":" + TERMS);
    }

    @Test
    @DisplayName("다음 결제 금액은 마지막으로 승인된 금액이다. 설정 가격을 바꿔도 같고, 다음 결제가 없으면 null이다")
    void nextBillingAmountIsLastApprovedAmount() {
        assertThat(fx.service.view(MEMBER).nextBillingAmount()).isNull();
        assertThat(fx.service.start(MEMBER, "fake-ok", TERMS).nextBillingAmount())
                .isEqualTo(990);

        var repriced = fx.serviceWithAmount(1_500);

        assertThat(repriced.plan().amount()).isEqualTo(1_500);
        assertThat(repriced.view(MEMBER).nextBillingAmount()).isEqualTo(990);
        assertThat(repriced.cancel(MEMBER).nextBillingAmount()).isNull();
        assertThat(repriced.resume(MEMBER).nextBillingAmount()).isEqualTo(990);
        assertThat(repriced.refund(MEMBER).nextBillingAmount()).isNull();
    }

    @Test
    @DisplayName("응답 스키마의 nextBillingAmount는 설명이 있는 정수이고 기존 필드는 그대로다")
    void mySubscriptionSchema() {
        var schema =
                ModelConverters.getInstance(true).read(MySubscription.class).get("MySubscription");

        assertThat(schema.getProperties().keySet())
                .containsExactlyInAnyOrder(
                        "tier",
                        "status",
                        "cancelScheduled",
                        "currentPeriodStart",
                        "currentPeriodEnd",
                        "benefitUntil",
                        "nextBillingAt",
                        "nextBillingAmount",
                        "card",
                        "refund");
        var amount = (io.swagger.v3.oas.models.media.Schema<?>)
                schema.getProperties().get("nextBillingAmount");
        assertThat(amount.getTypes()).contains("integer");
        assertThat(amount.getDescription()).contains("nextBillingAt");
    }

    @Test
    @DisplayName("약관 버전이 다르면 아무것도 남기지 않고 400")
    void termsMismatch() {
        assertCode(() -> fx.service.start(MEMBER, "fake-ok", "old"), ErrorCode.SUBSCRIPTION_TERMS_VERSION_MISMATCH);

        assertThat(fx.mapper.consents).isEmpty();
        assertThat(fx.mapper.subscriptions).isEmpty();
    }

    @Test
    @DisplayName("첫 결제 거절: 구독 없음(FAILED), 빌링키 삭제 표시(삭제는 주기 처리), 다시 시도하면 새 주문 번호로 성공")
    void firstPaymentDeclined() {
        assertCode(() -> fx.service.start(MEMBER, "fake-pay-decline", TERMS), ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("FAILED");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("FAILED");
        assertThat(fx.gateway.deletedKeys).isEmpty();
        fx.cycle.runOnce();
        assertThat(fx.mapper.methods.values()).singleElement().satisfies(m -> {
            assertThat(m.deletedAt).isNotNull();
            assertThat(m.cipher).isNull();
        });
        assertThat(fx.service.view(MEMBER).status()).isEqualTo("NONE");

        fx.subscribe();

        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
        assertThat(fx.mapper.payments.values())
                .extracting(p -> p.orderNo)
                .doesNotHaveDuplicates()
                .hasSize(2);
    }

    @Test
    @DisplayName("카드 등록 거절·결과 불명은 청구 없이 끝나고 다시 시도할 수 있다")
    void billingKeyIssueFailures() {
        assertCode(
                () -> fx.service.start(MEMBER, "fake-issue-decline", TERMS), ErrorCode.SUBSCRIPTION_PAYMENT_DECLINED);
        assertCode(
                () -> fx.service.start(MEMBER, "fake-issue-unknown", TERMS),
                ErrorCode.SUBSCRIPTION_PAYMENT_UNAVAILABLE);

        assertThat(fx.mapper.payments).isEmpty();
        assertThat(fx.mapper.subscriptions.values()).extracting(s -> s.status).containsOnly("FAILED");
        fx.subscribe();
        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("첫 결제 결과 불명: PENDING·FREE로 남고 다시 시작하면 409, 해지·환불도 409")
    void firstPaymentUnknown() {
        MySubscription mine = fx.service.start(MEMBER, "fake-pay-unknown", TERMS);

        assertThat(mine.status()).isEqualTo("PENDING");
        assertThat(mine.tier()).isEqualTo("FREE");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("UNKNOWN");
        assertCode(() -> fx.subscribe(), ErrorCode.SUBSCRIPTION_ALREADY_EXISTS);
        assertCode(() -> fx.service.cancel(MEMBER), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        assertThat(fx.mapper.payments).hasSize(1);
    }

    @Test
    @DisplayName("해지 예약은 반복해도 성공이고 기간 끝 전에는 되돌릴 수 있다")
    void cancelAndResume() {
        assertCode(() -> fx.service.cancel(MEMBER), ErrorCode.SUBSCRIPTION_NOT_FOUND);
        fx.subscribe();

        MySubscription canceled = fx.service.cancel(MEMBER);
        assertThat(canceled.cancelScheduled()).isTrue();
        assertThat(canceled.tier()).isEqualTo("PLUS");
        assertThat(canceled.nextBillingAt()).isNull();
        assertThat(fx.service.cancel(MEMBER).cancelScheduled()).isTrue();

        MySubscription resumed = fx.service.resume(MEMBER);
        assertThat(resumed.cancelScheduled()).isFalse();
        assertThat(resumed.nextBillingAt()).isEqualTo(resumed.currentPeriodEnd());

        fx.service.cancel(MEMBER);
        fx.clock.advance(Duration.ofDays(31));
        assertCode(() -> fx.service.resume(MEMBER), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        assertThat(fx.service.view(MEMBER).tier()).isEqualTo("FREE");
    }

    @Test
    @DisplayName("환불 성공: 결제 REFUNDED, 구독 EXPIRED, 혜택 종료, 빌링키는 응답 뒤 주기 처리가 삭제")
    void refundSuccess() {
        fx.subscribe();

        MySubscription mine = fx.service.refund(MEMBER);

        assertThat(mine.status()).isEqualTo("EXPIRED");
        assertThat(mine.tier()).isEqualTo("FREE");
        assertThat(mine.card()).isNull();
        assertThat(mine.refund().reason()).isEqualTo("NOT_ACTIVE");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("REFUNDED");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("REFUNDED");
        assertThat(fx.gateway.deletedKeys).isEmpty();
        fx.cycle.runOnce();
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
    }

    @Test
    @DisplayName("빌링키 삭제에 실패하면 환불은 끝나고 삭제 필요 표시만 남는다")
    void refundWithDeleteFailure() {
        fx.service.start(MEMBER, "fake-delete-fail", TERMS);

        assertThat(fx.service.refund(MEMBER).status()).isEqualTo("EXPIRED");
        fx.cycle.runOnce();

        assertThat(fx.mapper.methods.values()).singleElement().satisfies(m -> {
            assertThat(m.deleteRequestedAt).isNotNull();
            assertThat(m.deletedAt).isNull();
            assertThat(m.cipher).isNotNull();
        });
    }

    @Test
    @DisplayName("기간이 지났거나 유료분을 썼으면 409이고 상태는 그대로다")
    void refundNotEligible() {
        fx.subscribe();
        fx.mapper.onlyPayment().paidUsedAt = fx.mapper.onlyPayment().approvedAt;
        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_REFUND_PAID_USAGE);
        assertThat(fx.service.view(MEMBER).refund().reason()).isEqualTo("PAID_USAGE");

        fx.mapper.onlyPayment().paidUsedAt = null;
        fx.clock.advance(Duration.ofHours(168).plusSeconds(1));
        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_REFUND_PERIOD_EXPIRED);

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("결제사가 환불을 거절하면 ACTIVE로 되돌린다")
    void refundDeclined() {
        fx.service.start(MEMBER, "fake-refund-decline", TERMS);

        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_REFUND_DECLINED);

        assertThat(fx.service.view(MEMBER).status()).isEqualTo("ACTIVE");
        assertThat(fx.service.view(MEMBER).tier()).isEqualTo("PLUS");
        assertThat(fx.mapper.onlyPayment().refundRequestedAt).isNull();
        assertThat(fx.mapper.onlyPayment().failureCode).isEqualTo("NOT_CANCELABLE_PAYMENT");
    }

    @Test
    @DisplayName("환불 결과 불명이면 REFUNDING·FREE로 두고 다시 요청하면 409")
    void refundUnknown() {
        fx.service.start(MEMBER, "fake-refund-unknown", TERMS);

        MySubscription mine = fx.service.refund(MEMBER);

        assertThat(mine.status()).isEqualTo("REFUNDING");
        assertThat(mine.tier()).isEqualTo("FREE");
        assertThat(fx.mapper.onlyPayment().refundRequestedAt).isNotNull();
        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_STATE_CONFLICT);
        assertCode(() -> fx.subscribe(), ErrorCode.SUBSCRIPTION_ALREADY_EXISTS);
    }

    @Test
    @DisplayName("유료분 호출이 진행 중이면 환불을 거절하고, 반환으로 끝난 표시는 만료 뒤에 풀린다")
    void inFlightPaidCallBlocksRefund() {
        fx.subscribe();
        assertThat(fx.benefits.beginPaidUsage(MEMBER)).isPresent();

        assertCode(() -> fx.service.refund(MEMBER), ErrorCode.SUBSCRIPTION_REFUND_PAID_USAGE);

        fx.clock.advance(Duration.ofSeconds(45).plus(Duration.ofMinutes(2)));
        assertThat(fx.service.refund(MEMBER).status()).isEqualTo("EXPIRED");
        assertThat(fx.benefits.beginPaidUsage(MEMBER)).isEmpty();
    }

    @Test
    @DisplayName("탈퇴: 살아 있는 구독을 끝내고 빌링키는 주기 처리가 지우며 환불하지 않는다")
    void withdrawal() {
        fx.subscribe();
        new SubscriptionWithdrawal(fx.mapper).record(MEMBER, fx.mapper.onlyPayment().approvedAt);
        assertThat(fx.gateway.deletedKeys).isEmpty();
        fx.cycle.runOnce();

        assertThat(fx.mapper.onlySubscription().status).isEqualTo("EXPIRED");
        assertThat(fx.mapper.onlySubscription().endReason).isEqualTo("WITHDRAWN");
        assertThat(fx.mapper.onlyPayment().status).isEqualTo("SUCCEEDED");
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deletedAt).isNotNull());
        assertThat(fx.benefits.tierOf(MEMBER).name()).isEqualTo("FREE");
    }

    @Test
    @DisplayName("카드 등록 중에 탈퇴했으면 청구하지 않고 빌링키에 삭제 표시를 한다")
    void withdrawnBeforeCharge() {
        when(fx.members.lockForUpdate(MEMBER))
                .thenReturn(Optional.of(new MemberLock("ACTIVE", "n")))
                .thenReturn(Optional.of(new MemberLock("WITHDRAWN", "n")));

        assertCode(() -> fx.subscribe(), ErrorCode.AUTH_UNAUTHORIZED);

        assertThat(fx.mapper.payments).isEmpty();
        assertThat(fx.mapper.methods.values())
                .singleElement()
                .satisfies(m -> assertThat(m.deleteRequestedAt).isNotNull());
    }
}
