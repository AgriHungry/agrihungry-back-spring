package com.agrihungry.subscription.mapper;

import com.agrihungry.subscription.domain.PaymentStatus;
import com.agrihungry.subscription.domain.SubscriptionStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 구독 테이블 4개의 SQL. 시각은 Asia/Seoul 벽시계({@code DATETIME(6)})다.
 *
 * <p><b>잠금 순서:</b> 구독 상태를 바꾸는 트랜잭션은 회원 행({@code FOR UPDATE})을 먼저 잠근다. 유료분 사용 시작과 환불은 같은 구독 행을 {@link #lockById}로 잠가
 * 직렬화한다. 없는 행을 잠그는 문장은 두지 않는다(간격 잠금 교착을 피한다): 먼저 평범하게 읽고 기본 키로 잠근다.
 */
@Mapper
public interface SubscriptionMapper {

    record SubscriptionRow(
            long id,
            long memberId,
            String status,
            Long billingMethodId,
            LocalDateTime currentPeriodStart,
            LocalDateTime currentPeriodEnd,
            LocalDateTime benefitUntil,
            LocalDateTime nextBillingAt,
            boolean cancelScheduled) {

        public SubscriptionStatus state() {
            return SubscriptionStatus.valueOf(status);
        }
    }

    record BillingMethodRow(
            long id,
            long memberId,
            String customerKey,
            String billingKeyCipher,
            String cardIssuerCode,
            String cardLast4,
            LocalDateTime deleteRequestedAt,
            LocalDateTime deletedAt) {

        /** 빌링키를 아직 담은 적이 없는 행. */
        public boolean unused() {
            return billingKeyCipher == null && deleteRequestedAt == null && deletedAt == null;
        }

        @Override
        public String toString() {
            return "BillingMethodRow[id=" + id + ", memberId=" + memberId + "]";
        }
    }

    record PaymentRow(
            long id,
            String orderNo,
            String status,
            String paymentKey,
            LocalDateTime approvedAt,
            LocalDateTime paidHoldUntil,
            LocalDateTime paidUsedAt) {

        public PaymentStatus state() {
            return PaymentStatus.valueOf(status);
        }
    }

    /** {@code useGeneratedKeys}가 써 넣을 ID를 가진 삽입 인자. */
    @Getter
    @RequiredArgsConstructor
    final class NewRow {
        @Setter
        private Long id;
    }

    // ---------------------------------------------------------------- 구독

    /** 살아 있는 구독(PENDING·ACTIVE·PAST_DUE·REFUNDING). 잠그지 않는다. */
    Optional<SubscriptionRow> findLive(@Param("memberId") long memberId);

    /** 화면에 보여 줄 가장 최근 구독. {@code FAILED}는 없는 것으로 친다. */
    Optional<SubscriptionRow> findLatestVisible(@Param("memberId") long memberId);

    /** 행을 배타 잠금으로 다시 읽는다. */
    Optional<SubscriptionRow> lockById(@Param("id") long id);

    default long insertPending(long memberId, String planCode, LocalDateTime now) {
        NewRow row = new NewRow();
        insertSubscriptionRow(row, memberId, planCode, now);
        return row.getId();
    }

    /** {@link #insertPending} 전용. 직접 부르지 않는다. */
    void insertSubscriptionRow(
            @Param("row") NewRow row,
            @Param("memberId") long memberId,
            @Param("planCode") String planCode,
            @Param("now") LocalDateTime now);

    void attachBillingMethod(
            @Param("id") long id, @Param("billingMethodId") long billingMethodId, @Param("now") LocalDateTime now);

    /** PENDING → ACTIVE. 혜택 종료·다음 결제 시각은 기간 끝이다. */
    void activate(
            @Param("id") long id,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("now") LocalDateTime now);

    /** PENDING → FAILED. */
    void markFailed(@Param("id") long id, @Param("now") LocalDateTime now);

    void scheduleCancel(@Param("id") long id, @Param("now") LocalDateTime now);

    void resume(@Param("id") long id, @Param("now") LocalDateTime now);

    /** ACTIVE → REFUNDING. */
    void startRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    /** REFUNDING → ACTIVE(결제사가 환불을 거절). */
    void restoreAfterRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 살아 있는 구독을 끝내고 혜택을 지금 끝낸다. */
    void end(@Param("id") long id, @Param("endReason") String endReason, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 결제 수단

    Optional<BillingMethodRow> findLatestBillingMethod(@Param("memberId") long memberId);

    Optional<BillingMethodRow> findBillingMethod(@Param("id") long id);

    default long insertBillingMethod(long memberId, String customerKey, LocalDateTime now) {
        NewRow row = new NewRow();
        insertBillingMethodRow(row, memberId, customerKey, now);
        return row.getId();
    }

    /** {@link #insertBillingMethod} 전용. 직접 부르지 않는다. */
    void insertBillingMethodRow(
            @Param("row") NewRow row,
            @Param("memberId") long memberId,
            @Param("customerKey") String customerKey,
            @Param("now") LocalDateTime now);

    void storeBillingKey(
            @Param("id") long id,
            @Param("cipher") String cipher,
            @Param("issuerCode") String issuerCode,
            @Param("last4") String last4,
            @Param("now") LocalDateTime now);

    /** 담긴 빌링키에 삭제 필요 표시를 한다. 이미 표시했거나 빌링키가 없으면 그대로다. */
    void requestDeletion(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 이 회원의 아직 표시하지 않은 빌링키 행. */
    List<Long> billingMethodsInUse(@Param("memberId") long memberId);

    /** 삭제 필요 표시가 있고 아직 지우지 못한 행. */
    List<BillingMethodRow> pendingDeletions(@Param("memberId") long memberId);

    /** 결제사에서 지웠다. 암호문도 지운다. */
    void markDeleted(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 결제

    void insertPayment(
            @Param("subscriptionId") long subscriptionId,
            @Param("sequenceNo") int sequenceNo,
            @Param("orderNo") String orderNo,
            @Param("amount") int amount,
            @Param("now") LocalDateTime now);

    /** 가장 최근 성공 결제를 배타 잠금으로(현재 값을) 읽는다. */
    Optional<PaymentRow> lockLatestSucceeded(@Param("subscriptionId") long subscriptionId);

    Optional<PaymentRow> findLatestSucceeded(@Param("subscriptionId") long subscriptionId);

    void succeed(
            @Param("orderNo") String orderNo,
            @Param("paymentKey") String paymentKey,
            @Param("approvedAt") LocalDateTime approvedAt,
            @Param("now") LocalDateTime now);

    void fail(
            @Param("orderNo") String orderNo,
            @Param("failureCode") String failureCode,
            @Param("now") LocalDateTime now);

    void unknown(@Param("orderNo") String orderNo, @Param("now") LocalDateTime now);

    /** 진행 중 표시를 늦추기만 한다(동시 호출이 먼저 남긴 더 늦은 시각을 줄이지 않는다). */
    void holdPaidUsage(@Param("id") long id, @Param("until") LocalDateTime until, @Param("now") LocalDateTime now);

    /** 처음 한 번만 적는다. */
    void markPaidUsed(@Param("id") long id, @Param("now") LocalDateTime now);

    void requestRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    void declineRefund(@Param("id") long id, @Param("failureCode") String failureCode, @Param("now") LocalDateTime now);

    void refunded(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 동의

    void insertConsent(
            @Param("memberId") long memberId,
            @Param("termsVersion") String termsVersion,
            @Param("now") LocalDateTime now);
}
