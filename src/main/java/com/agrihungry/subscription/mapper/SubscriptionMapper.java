package com.agrihungry.subscription.mapper;

import com.agrihungry.subscription.domain.BillingPeriod;
import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.domain.NoticeKind;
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
 * 구독 테이블 5개의 SQL. 시각은 Asia/Seoul 벽시계({@code DATETIME(6)})다.
 *
 * <p><b>잠금 순서:</b> 구독 상태를 바꾸는 트랜잭션은 회원 행({@code FOR UPDATE})을 먼저 잠근다. 유료분 사용 시작과 환불은 같은 구독 행을 {@link #lockById}로 잠가
 * 직렬화한다. 없는 행을 잠그는 문장은 두지 않는다(간격 잠금 교착을 피한다): 먼저 평범하게 읽고 기본 키로 잠근다. 예외는 주기 처리의 가져가기({@code lockDue*}·{@code lockStale*})로,
 * {@code SKIP LOCKED}로 한 행만 잠가 임대를 적고 바로 커밋한다(그 트랜잭션은 다른 잠금을 기다리지 않는다).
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
            boolean cancelScheduled,
            LocalDateTime billingAnchorAt,
            int retryCount,
            LocalDateTime pastDueSince,
            LocalDateTime createdAt,
            int billingAnchorSequence) {

        public SubscriptionStatus state() {
            return SubscriptionStatus.valueOf(status);
        }

        /** 지금 기간 다음에 낼 회차. */
        public int nextCycle() {
            return billingAnchorSequence + BillingPeriod.nextCycle(billingAnchorAt, currentPeriodEnd);
        }

        /** {@code cycle} 회차 기간의 끝. */
        public LocalDateTime periodEndOf(int cycle) {
            return BillingPeriod.endOf(billingAnchorAt, cycle - billingAnchorSequence);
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
            LocalDateTime deletedAt,
            int deleteAttempts) {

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
            long subscriptionId,
            int sequenceNo,
            String orderNo,
            String status,
            String paymentKey,
            LocalDateTime approvedAt,
            LocalDateTime paidHoldUntil,
            LocalDateTime paidUsedAt,
            LocalDateTime requestedAt,
            LocalDateTime refundRequestedAt,
            String failureKind,
            int refundAttempts) {

        public PaymentStatus state() {
            return PaymentStatus.valueOf(status);
        }
    }

    /** 결제 내역 한 줄. 결제 키·주문 번호·실패 코드는 읽지 않는다. */
    record HistoryRow(
            int sequenceNo,
            int amount,
            String status,
            LocalDateTime requestedAt,
            LocalDateTime approvedAt,
            LocalDateTime refundedAt) {}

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

    /** PENDING → ACTIVE. 혜택 종료·다음 결제 시각은 기간 끝이고, 기간 시작이 이후 기간 계산의 기준이 된다. */
    void activate(
            @Param("id") long id,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("now") LocalDateTime now);

    /** 갱신 성공(ACTIVE·PAST_DUE → ACTIVE). 해지 예약은 유지하며 그때는 다음 결제 시각이 없다. */
    void renew(
            @Param("id") long id,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("now") LocalDateTime now);

    /** ACTIVE → PAST_DUE. {@code now}가 첫 실패 시각이다. */
    void markPastDue(
            @Param("id") long id,
            @Param("benefitUntil") LocalDateTime benefitUntil,
            @Param("nextBillingAt") LocalDateTime nextBillingAt,
            @Param("now") LocalDateTime now);

    void scheduleRetry(
            @Param("id") long id,
            @Param("retryCount") int retryCount,
            @Param("nextBillingAt") LocalDateTime nextBillingAt,
            @Param("now") LocalDateTime now);

    /** 밀린 회차를 건너뛰었다. 이후 기간은 {@code anchorAt}부터 세고, 그 앞의 회차 수는 {@code anchorSequence}다. */
    void rebaseAnchor(
            @Param("id") long id,
            @Param("anchorAt") LocalDateTime anchorAt,
            @Param("anchorSequence") int anchorSequence,
            @Param("now") LocalDateTime now);

    /** 회원 탓이 아닌 이유로 청구하지 못했다. 상태는 두고 다음 시도만 미룬다. */
    void postponeBilling(
            @Param("id") long id, @Param("nextBillingAt") LocalDateTime nextBillingAt, @Param("now") LocalDateTime now);

    /** PENDING → FAILED. */
    void markFailed(@Param("id") long id, @Param("now") LocalDateTime now);

    void scheduleCancel(@Param("id") long id, @Param("now") LocalDateTime now);

    void resume(@Param("id") long id, @Param("now") LocalDateTime now);

    /** ACTIVE → REFUNDING. */
    void startRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    /** REFUNDING → ACTIVE(결제사가 환불을 거절). */
    void restoreAfterRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 살아 있는 구독을 끝낸다. 남은 혜택은 지금 끝난다(이미 지난 혜택 종료 시각은 그대로). */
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

    /** 결제사에서 지웠다. 암호문도 지운다. */
    void markDeleted(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 결제

    void insertPayment(
            @Param("subscriptionId") long subscriptionId,
            @Param("sequenceNo") int sequenceNo,
            @Param("attemptNo") int attemptNo,
            @Param("orderNo") String orderNo,
            @Param("amount") int amount,
            @Param("now") LocalDateTime now);

    /** 가장 최근 성공 결제를 배타 잠금으로(현재 값을) 읽는다. */
    Optional<PaymentRow> lockLatestSucceeded(@Param("subscriptionId") long subscriptionId);

    Optional<PaymentRow> findLatestSucceeded(@Param("subscriptionId") long subscriptionId);

    /** 마지막으로 승인돼 남아 있는 결제({@code SUCCEEDED})의 금액. 환불·취소한 결제({@code REFUNDED})는 보지 않는다. */
    Optional<Integer> findLatestPaidAmount(@Param("subscriptionId") long subscriptionId);

    /**
     * 갱신 결제에 청구하고 안내하는 금액: 구독자가 마지막으로 동의해 승인된 금액이다. 설정 가격을 바꿔도 다시 동의하지 않은 구독에는 적용하지 않는다. 승인된 결제가 없으면
     * {@code planAmount}.
     */
    default int renewalAmount(long subscriptionId, int planAmount) {
        return findLatestPaidAmount(subscriptionId).orElse(planAmount);
    }

    Optional<PaymentRow> findPayment(@Param("id") long id);

    /** 그 회차의 시도, 시도 순서대로. */
    List<PaymentRow> attempts(@Param("subscriptionId") long subscriptionId, @Param("sequenceNo") int sequenceNo);

    int countPayments(@Param("subscriptionId") long subscriptionId);

    /** 결과를 아직 모르는({@code REQUESTED}·{@code UNKNOWN}) 결제 수. */
    int countInFlight(@Param("subscriptionId") long subscriptionId);

    /** 회원의 모든 구독의 결제, 최신순. 회원 탓이 아닌 실패 시도({@code failure_kind})는 뺀다. */
    List<HistoryRow> history(@Param("memberId") long memberId, @Param("limit") int limit);

    /** @return 바뀐 행 수. 0이면 이미 결과를 적은 것이다 */
    int succeed(
            @Param("orderNo") String orderNo,
            @Param("paymentKey") String paymentKey,
            @Param("approvedAt") LocalDateTime approvedAt,
            @Param("now") LocalDateTime now);

    /**
     * @param kind {@link FailureKind#CARD}는 {@code failure_kind}를 비운다
     * @return 바뀐 행 수. 0이면 이미 결과를 적은 것이다
     */
    int fail(
            @Param("orderNo") String orderNo,
            @Param("failureCode") String failureCode,
            @Param("kind") FailureKind kind,
            @Param("now") LocalDateTime now);

    /** 원인 모름으로 닫은 시도를 다시 {@code UNKNOWN}으로 연다(뒤늦게 결제사에 결과가 생겼다). @return 0이면 그런 행이 아니다 */
    int reopen(@Param("id") long id, @Param("now") LocalDateTime now);

    void unknown(@Param("orderNo") String orderNo, @Param("now") LocalDateTime now);

    /** 진행 중 표시를 늦추기만 한다(동시 호출이 먼저 남긴 더 늦은 시각을 줄이지 않는다). */
    void holdPaidUsage(@Param("id") long id, @Param("until") LocalDateTime until, @Param("now") LocalDateTime now);

    /** 유료분을 마지막으로 쓴 시각을 적는다. 쓸 때마다 갱신하며, 갱신 승인 때 직전 결제의 값을 옮길 때도 쓴다. */
    void markPaidUsed(@Param("id") long id, @Param("now") LocalDateTime now);

    void requestRefund(@Param("id") long id, @Param("now") LocalDateTime now);

    void declineRefund(@Param("id") long id, @Param("failureCode") String failureCode, @Param("now") LocalDateTime now);

    void refunded(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 자동 취소를 보내기 전에 환불 요청 시각(처음 값 유지)을 적는다. @return 0이면 결과가 이미 있거나 상한이다 */
    int requestAutoRefund(@Param("id") long id, @Param("maxAttempts") int maxAttempts, @Param("now") LocalDateTime now);

    /** 거절됐거나 장애가 아닌 이유로 결과를 모르는 자동 취소를 센다. 장애는 세지 않는다. */
    void countRefundAttempt(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 주기 처리의 가져가기

    Optional<SubscriptionRow> lockDueCharge(@Param("now") LocalDateTime now);

    Optional<SubscriptionRow> lockDueExpiry(@Param("now") LocalDateTime now);

    /** {@code before} 전에 만들었고 결제 행이 없는 PENDING. */
    Optional<SubscriptionRow> lockStalePending(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    void leaseSubscription(@Param("id") long id, @Param("until") LocalDateTime until);

    /** {@code before} 전에 요청했고 결과를 모르는 결제. */
    Optional<PaymentRow> lockStalePayment(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    /** {@code before} 전에 환불을 요청했고 아직 {@code SUCCEEDED}인 결제. */
    Optional<PaymentRow> lockStaleRefund(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    void leasePayment(@Param("id") long id, @Param("until") LocalDateTime until);

    Optional<BillingMethodRow> lockDueDeletion(@Param("maxAttempts") int maxAttempts, @Param("now") LocalDateTime now);

    void leaseBillingMethod(@Param("id") long id, @Param("until") LocalDateTime until);

    void countDeleteAttempt(@Param("id") long id, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 결제 실패 안내

    /** 보낼 안내 한 건. */
    record NoticeRow(long id, long subscriptionId, int sequenceNo, String kind, int attempts, LocalDateTime createdAt) {

        public NoticeKind type() {
            return NoticeKind.valueOf(kind);
        }
    }

    /**
     * 안내를 보낼지 정하고 메일을 만드는 데 쓰는 지금 값.
     *
     * @param otherLive 이 회원에게 이 구독이 아닌 살아 있는 구독이 있다(다시 구독했다)
     */
    record NoticeTarget(
            long memberId,
            String memberStatus,
            String email,
            String subscriptionStatus,
            String endReason,
            boolean cancelScheduled,
            LocalDateTime nextBillingAt,
            LocalDateTime benefitUntil,
            String cardLast4,
            boolean otherLive) {

        @Override
        public String toString() {
            // 기본 record toString은 메일 주소를 드러낸다.
            return "NoticeTarget[memberId=" + memberId + ", subscriptionStatus=" + subscriptionStatus + "]";
        }
    }

    /** 같은 구독·회차·종류가 이미 있으면 아무것도 하지 않는다. 결제 결과를 적는 트랜잭션 안에서 부른다. */
    void insertNotice(
            @Param("subscriptionId") long subscriptionId,
            @Param("sequenceNo") int sequenceNo,
            @Param("kind") NoticeKind kind,
            @Param("now") LocalDateTime now);

    Optional<NoticeRow> lockDueNotice(@Param("now") LocalDateTime now);

    void leaseNotice(@Param("id") long id, @Param("until") LocalDateTime until);

    Optional<NoticeTarget> noticeTarget(@Param("subscriptionId") long subscriptionId);

    /** @return 0이면 이미 끝난 안내다 */
    int finishNotice(
            @Param("id") long id,
            @Param("status") String status,
            @Param("resultCode") String resultCode,
            @Param("now") LocalDateTime now);

    /** 전달되지 않은 것이 확실한 발송을 세고 다음 시도 시각을 적는다. */
    void retryNotice(
            @Param("id") long id, @Param("nextAttemptAt") LocalDateTime nextAttemptAt, @Param("now") LocalDateTime now);

    // ---------------------------------------------------------------- 동의

    void insertConsent(
            @Param("memberId") long memberId,
            @Param("termsVersion") String termsVersion,
            @Param("now") LocalDateTime now);
}
