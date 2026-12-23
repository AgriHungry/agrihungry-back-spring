package com.agrihungry.subscription.support;

import com.agrihungry.subscription.domain.FailureKind;
import com.agrihungry.subscription.domain.NoticeKind;
import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * DB 없이 서비스 흐름을 보는 메모리 대역. SQL의 상태 조건(WHERE)을 그대로 흉내 낸다. SQL·잠금·제약 자체는 {@code SubscriptionIntegrationTest}가 실제 MySQL로 본다.
 */
public class InMemorySubscriptionMapper implements SubscriptionMapper {

    public static class Sub {
        public long id;
        public long memberId;
        public String status = "PENDING";
        public String endReason;
        public Long billingMethodId;
        public LocalDateTime start;
        public LocalDateTime end;
        public LocalDateTime benefitUntil;
        public LocalDateTime nextBillingAt;
        public boolean cancelScheduled;
        public LocalDateTime anchor;
        public int retryCount;
        public LocalDateTime pastDueSince;
        public LocalDateTime createdAt;
        public LocalDateTime leaseUntil;
        public int anchorSequence;
    }

    public static class Method {
        public long id;
        public long memberId;
        public String customerKey;
        public String cipher;
        public String issuerCode;
        public String last4;
        public LocalDateTime deleteRequestedAt;
        public LocalDateTime deletedAt;
        public int deleteAttempts;
        public LocalDateTime leaseUntil;
    }

    public static class Payment {
        public long id;
        public long subscriptionId;
        public int sequenceNo;
        public int attemptNo;
        public LocalDateTime requestedAt;
        public LocalDateTime leaseUntil;
        public String orderNo;
        public int amount;
        public String status = "REQUESTED";
        public String paymentKey;
        public String failureCode;
        public LocalDateTime approvedAt;
        public LocalDateTime paidHoldUntil;
        public LocalDateTime paidUsedAt;
        public LocalDateTime refundRequestedAt;
        public LocalDateTime refundedAt;
        public String failureKind;
        public int refundAttempts;
    }

    public final Map<Long, Sub> subscriptions = new LinkedHashMap<>();
    public final Map<Long, Method> methods = new LinkedHashMap<>();
    public final Map<Long, Payment> payments = new LinkedHashMap<>();
    public final Map<Long, Notice> notices = new LinkedHashMap<>();
    /** 회원 상태(없으면 ACTIVE). 메일 주소는 {@link #emailOf}. */
    public final Map<Long, String> memberStatus = new HashMap<>();

    public static class Notice {
        public long id;
        public long subscriptionId;
        public int sequenceNo;
        public String kind;
        public String status = "PENDING";
        public String resultCode;
        public int attempts;
        public LocalDateTime nextAttemptAt;
        public LocalDateTime leaseUntil;
        public LocalDateTime finishedAt;
        public LocalDateTime createdAt;
    }

    public static String emailOf(long memberId) {
        return "member-" + memberId + "@example.com";
    }

    public final List<String> consents = new ArrayList<>();
    private long sequence;

    public Sub onlySubscription() {
        return subscriptions.values().iterator().next();
    }

    public Payment onlyPayment() {
        return payments.values().iterator().next();
    }

    private static boolean live(Sub sub) {
        return List.of("PENDING", "ACTIVE", "PAST_DUE", "REFUNDING").contains(sub.status);
    }

    private static SubscriptionRow row(Sub s) {
        return new SubscriptionRow(
                s.id,
                s.memberId,
                s.status,
                s.billingMethodId,
                s.start,
                s.end,
                s.benefitUntil,
                s.nextBillingAt,
                s.cancelScheduled,
                s.anchor,
                s.retryCount,
                s.pastDueSince,
                s.createdAt,
                s.anchorSequence);
    }

    private static BillingMethodRow row(Method m) {
        return new BillingMethodRow(
                m.id,
                m.memberId,
                m.customerKey,
                m.cipher,
                m.issuerCode,
                m.last4,
                m.deleteRequestedAt,
                m.deletedAt,
                m.deleteAttempts);
    }

    private static PaymentRow row(Payment p) {
        return new PaymentRow(
                p.id,
                p.subscriptionId,
                p.sequenceNo,
                p.orderNo,
                p.status,
                p.paymentKey,
                p.approvedAt,
                p.paidHoldUntil,
                p.paidUsedAt,
                p.requestedAt,
                p.refundRequestedAt,
                p.failureKind,
                p.refundAttempts);
    }

    @Override
    public Optional<SubscriptionRow> findLive(long memberId) {
        return subscriptions.values().stream()
                .filter(s -> s.memberId == memberId && live(s))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<SubscriptionRow> findLatestVisible(long memberId) {
        return subscriptions.values().stream()
                .filter(s -> s.memberId == memberId && !s.status.equals("FAILED"))
                .max(Comparator.comparingLong(s -> s.id))
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<SubscriptionRow> lockById(long id) {
        return Optional.ofNullable(subscriptions.get(id)).map(InMemorySubscriptionMapper::row);
    }

    @Override
    public void insertSubscriptionRow(NewRow row, long memberId, String planCode, LocalDateTime now) {
        if (findLive(memberId).isPresent()) {
            throw new IllegalStateException("uk_subscription_live_member");
        }
        Sub sub = new Sub();
        sub.id = ++sequence;
        sub.memberId = memberId;
        sub.createdAt = now;
        subscriptions.put(sub.id, sub);
        row.setId(sub.id);
    }

    @Override
    public void attachBillingMethod(long id, long billingMethodId, LocalDateTime now) {
        subscriptions.get(id).billingMethodId = billingMethodId;
    }

    @Override
    public void activate(long id, LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("PENDING")) {
            s.status = "ACTIVE";
            s.start = start;
            s.end = end;
            s.benefitUntil = end;
            s.nextBillingAt = end;
            s.anchor = start;
        }
    }

    @Override
    public void renew(long id, LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("ACTIVE") || s.status.equals("PAST_DUE")) {
            s.status = "ACTIVE";
            s.start = start;
            s.end = end;
            s.benefitUntil = end;
            s.nextBillingAt = s.cancelScheduled ? null : end;
            s.retryCount = 0;
            s.pastDueSince = null;
        }
    }

    @Override
    public void rebaseAnchor(long id, LocalDateTime anchorAt, int anchorSequence, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("ACTIVE") || s.status.equals("PAST_DUE")) {
            s.anchor = anchorAt;
            s.anchorSequence = anchorSequence;
        }
    }

    @Override
    public void markPastDue(long id, LocalDateTime benefitUntil, LocalDateTime nextBillingAt, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("ACTIVE")) {
            s.status = "PAST_DUE";
            s.pastDueSince = now;
            s.retryCount = 0;
            s.benefitUntil = benefitUntil;
            s.nextBillingAt = nextBillingAt;
        }
    }

    @Override
    public void scheduleRetry(long id, int retryCount, LocalDateTime nextBillingAt, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("PAST_DUE")) {
            s.retryCount = retryCount;
            s.nextBillingAt = nextBillingAt;
        }
    }

    @Override
    public void postponeBilling(long id, LocalDateTime nextBillingAt, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if ((s.status.equals("ACTIVE") || s.status.equals("PAST_DUE")) && !s.cancelScheduled) {
            s.nextBillingAt = nextBillingAt;
        }
    }

    @Override
    public void markFailed(long id, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("PENDING")) {
            s.status = "FAILED";
            s.endReason = "FIRST_PAYMENT_FAILED";
        }
    }

    @Override
    public void scheduleCancel(long id, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("ACTIVE")) {
            s.cancelScheduled = true;
            s.nextBillingAt = null;
        }
    }

    @Override
    public void resume(long id, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (s.status.equals("ACTIVE")) {
            s.cancelScheduled = false;
            s.nextBillingAt = s.end;
        }
    }

    @Override
    public void startRefund(long id, LocalDateTime now) {
        if (subscriptions.get(id).status.equals("ACTIVE")) {
            subscriptions.get(id).status = "REFUNDING";
        }
    }

    @Override
    public void restoreAfterRefund(long id, LocalDateTime now) {
        if (subscriptions.get(id).status.equals("REFUNDING")) {
            subscriptions.get(id).status = "ACTIVE";
        }
    }

    @Override
    public void end(long id, String endReason, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        if (live(s)) {
            s.status = "EXPIRED";
            s.endReason = endReason;
            s.benefitUntil = s.benefitUntil == null || now.isBefore(s.benefitUntil) ? now : s.benefitUntil;
            s.nextBillingAt = null;
        }
    }

    @Override
    public Optional<BillingMethodRow> findLatestBillingMethod(long memberId) {
        return methods.values().stream()
                .filter(m -> m.memberId == memberId)
                .max(Comparator.comparingLong(m -> m.id))
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<BillingMethodRow> findBillingMethod(long id) {
        return Optional.ofNullable(methods.get(id)).map(InMemorySubscriptionMapper::row);
    }

    @Override
    public void insertBillingMethodRow(NewRow row, long memberId, String customerKey, LocalDateTime now) {
        Method method = new Method();
        method.id = ++sequence;
        method.memberId = memberId;
        method.customerKey = customerKey;
        methods.put(method.id, method);
        row.setId(method.id);
    }

    @Override
    public void storeBillingKey(long id, String cipher, String issuerCode, String last4, LocalDateTime now) {
        Method m = methods.get(id);
        m.cipher = cipher;
        m.issuerCode = issuerCode;
        m.last4 = last4;
    }

    @Override
    public void requestDeletion(long id, LocalDateTime now) {
        Method m = methods.get(id);
        if (m.cipher != null && m.deleteRequestedAt == null) {
            m.deleteRequestedAt = now;
        }
    }

    @Override
    public List<Long> billingMethodsInUse(long memberId) {
        return methods.values().stream()
                .filter(m -> m.memberId == memberId && m.cipher != null && m.deleteRequestedAt == null)
                .map(m -> m.id)
                .toList();
    }

    @Override
    public void markDeleted(long id, LocalDateTime now) {
        Method m = methods.get(id);
        if (m.deletedAt == null) {
            m.deletedAt = now;
            m.cipher = null;
        }
    }

    @Override
    public void insertPayment(
            long subscriptionId, int sequenceNo, int attemptNo, String orderNo, int amount, LocalDateTime now) {
        boolean duplicate = payments.values().stream()
                .anyMatch(p -> p.orderNo.equals(orderNo)
                        || (p.subscriptionId == subscriptionId
                                && p.sequenceNo == sequenceNo
                                && p.attemptNo == attemptNo));
        if (duplicate) {
            throw new IllegalStateException("uk_subscription_payment");
        }
        Payment p = new Payment();
        p.attemptNo = attemptNo;
        p.requestedAt = now;
        p.id = ++sequence;
        p.subscriptionId = subscriptionId;
        p.sequenceNo = sequenceNo;
        p.orderNo = orderNo;
        p.amount = amount;
        payments.put(p.id, p);
    }

    @Override
    public Optional<PaymentRow> lockLatestSucceeded(long subscriptionId) {
        return findLatestSucceeded(subscriptionId);
    }

    @Override
    public Optional<PaymentRow> findLatestSucceeded(long subscriptionId) {
        return payments.values().stream()
                .filter(p -> p.subscriptionId == subscriptionId && p.status.equals("SUCCEEDED"))
                .max(Comparator.comparingInt(p -> p.sequenceNo))
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<Integer> findLatestPaidAmount(long subscriptionId) {
        return payments.values().stream()
                .filter(p -> p.subscriptionId == subscriptionId && p.status.equals("SUCCEEDED"))
                .max(Comparator.comparingInt(p -> p.sequenceNo))
                .map(p -> p.amount);
    }

    private Optional<Payment> inFlight(String orderNo) {
        return payments.values().stream()
                .filter(p -> p.orderNo.equals(orderNo) && (p.status.equals("REQUESTED") || p.status.equals("UNKNOWN")))
                .findFirst();
    }

    @Override
    public int succeed(String orderNo, String paymentKey, LocalDateTime approvedAt, LocalDateTime now) {
        Optional<Payment> found = inFlight(orderNo);
        found.ifPresent(p -> {
            p.status = "SUCCEEDED";
            p.paymentKey = paymentKey;
            p.approvedAt = approvedAt;
        });
        return found.isPresent() ? 1 : 0;
    }

    @Override
    public int fail(String orderNo, String failureCode, FailureKind kind, LocalDateTime now) {
        Optional<Payment> found = inFlight(orderNo);
        found.ifPresent(p -> {
            p.status = "FAILED";
            p.failureCode = failureCode;
            p.failureKind = kind == FailureKind.CARD ? null : kind.name();
        });
        return found.isPresent() ? 1 : 0;
    }

    @Override
    public int reopen(long id, LocalDateTime now) {
        Payment p = payments.get(id);
        if (!p.status.equals("FAILED") || !"UNCONFIRMED".equals(p.failureKind)) {
            return 0;
        }
        p.status = "UNKNOWN";
        p.failureCode = null;
        p.failureKind = null;
        return 1;
    }

    @Override
    public void unknown(String orderNo, LocalDateTime now) {
        inFlight(orderNo).ifPresent(p -> p.status = "UNKNOWN");
    }

    @Override
    public void holdPaidUsage(long id, LocalDateTime until, LocalDateTime now) {
        Payment p = payments.get(id);
        if (p.paidHoldUntil == null || p.paidHoldUntil.isBefore(until)) {
            p.paidHoldUntil = until;
        }
    }

    @Override
    public void markPaidUsed(long id, LocalDateTime now) {
        payments.get(id).paidUsedAt = now;
    }

    @Override
    public void requestRefund(long id, LocalDateTime now) {
        Payment p = payments.get(id);
        if (p.status.equals("SUCCEEDED")) {
            p.refundRequestedAt = now;
        }
    }

    @Override
    public void declineRefund(long id, String failureCode, LocalDateTime now) {
        Payment p = payments.get(id);
        if (p.status.equals("SUCCEEDED")) {
            p.refundRequestedAt = null;
            p.failureCode = failureCode;
        }
    }

    @Override
    public void refunded(long id, LocalDateTime now) {
        Payment p = payments.get(id);
        if (p.status.equals("SUCCEEDED")) {
            p.status = "REFUNDED";
            p.refundedAt = now;
        }
    }

    @Override
    public Optional<PaymentRow> findPayment(long id) {
        return Optional.ofNullable(payments.get(id)).map(InMemorySubscriptionMapper::row);
    }

    @Override
    public List<PaymentRow> attempts(long subscriptionId, int sequenceNo) {
        return payments.values().stream()
                .filter(p -> p.subscriptionId == subscriptionId && p.sequenceNo == sequenceNo)
                .sorted(Comparator.comparingInt(p -> p.attemptNo))
                .map(InMemorySubscriptionMapper::row)
                .toList();
    }

    @Override
    public int countPayments(long subscriptionId) {
        return (int) payments.values().stream()
                .filter(p -> p.subscriptionId == subscriptionId)
                .count();
    }

    @Override
    public int countInFlight(long subscriptionId) {
        return (int) payments.values().stream()
                .filter(p -> p.subscriptionId == subscriptionId && unresolved(p))
                .count();
    }

    private static boolean unresolved(Payment p) {
        return p.status.equals("REQUESTED") || p.status.equals("UNKNOWN");
    }

    @Override
    public List<HistoryRow> history(long memberId, int limit) {
        return payments.values().stream()
                .filter(p -> subscriptions.get(p.subscriptionId).memberId == memberId && p.failureKind == null)
                .sorted(Comparator.<Payment, LocalDateTime>comparing(p -> p.requestedAt)
                        .thenComparingLong(p -> p.id)
                        .reversed())
                .limit(limit)
                .map(p -> new HistoryRow(p.sequenceNo, p.amount, p.status, p.requestedAt, p.approvedAt, p.refundedAt))
                .toList();
    }

    @Override
    public int requestAutoRefund(long id, int maxAttempts, LocalDateTime now) {
        Payment p = payments.get(id);
        if (!unresolved(p) || p.refundAttempts >= maxAttempts) {
            return 0;
        }
        p.refundRequestedAt = p.refundRequestedAt == null ? now : p.refundRequestedAt;
        return 1;
    }

    @Override
    public void countRefundAttempt(long id, LocalDateTime now) {
        Payment p = payments.get(id);
        if (unresolved(p)) {
            p.refundAttempts++;
        }
    }

    /** XML의 {@code ORDER BY lease_until, id}. MySQL은 NULL이 먼저다. */
    private static <T> Comparator<T> byLease(Function<T, LocalDateTime> lease, ToLongFunction<T> id) {
        return Comparator.comparing(lease, Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
                .thenComparingLong(id);
    }

    private static boolean free(LocalDateTime leaseUntil, LocalDateTime now) {
        return leaseUntil == null || !leaseUntil.isAfter(now);
    }

    private static boolean due(LocalDateTime at, LocalDateTime now) {
        return at != null && !at.isAfter(now);
    }

    @Override
    public Optional<SubscriptionRow> lockDueCharge(LocalDateTime now) {
        return subscriptions.values().stream()
                .filter(s -> (s.status.equals("ACTIVE") || s.status.equals("PAST_DUE"))
                        && !s.cancelScheduled
                        && due(s.nextBillingAt, now)
                        && free(s.leaseUntil, now)
                        && countInFlight(s.id) == 0)
                .sorted(Comparator.<Sub, LocalDateTime>comparing(s -> s.nextBillingAt)
                        .thenComparingLong(s -> s.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<SubscriptionRow> lockDueExpiry(LocalDateTime now) {
        return subscriptions.values().stream()
                .filter(s -> s.status.equals("ACTIVE")
                        && s.cancelScheduled
                        && due(s.end, now)
                        && free(s.leaseUntil, now)
                        && countInFlight(s.id) == 0)
                .sorted(Comparator.<Sub, LocalDateTime>comparing(s -> s.end).thenComparingLong(s -> s.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<SubscriptionRow> lockStalePending(LocalDateTime before, LocalDateTime now) {
        return subscriptions.values().stream()
                .filter(s -> s.status.equals("PENDING")
                        && due(s.createdAt, before)
                        && free(s.leaseUntil, now)
                        && countPayments(s.id) == 0)
                .sorted(Comparator.<Sub>comparingLong(s -> s.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public void leaseSubscription(long id, LocalDateTime until) {
        subscriptions.get(id).leaseUntil = until;
    }

    @Override
    public Optional<PaymentRow> lockStalePayment(LocalDateTime before, LocalDateTime now) {
        return payments.values().stream()
                .filter(p -> unresolved(p) && due(p.requestedAt, before) && free(p.leaseUntil, now))
                .sorted(byLease((Payment p) -> p.leaseUntil, p -> p.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public Optional<PaymentRow> lockStaleRefund(LocalDateTime before, LocalDateTime now) {
        return payments.values().stream()
                .filter(p ->
                        p.status.equals("SUCCEEDED") && due(p.refundRequestedAt, before) && free(p.leaseUntil, now))
                .sorted(byLease((Payment p) -> p.leaseUntil, p -> p.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public void leasePayment(long id, LocalDateTime until) {
        payments.get(id).leaseUntil = until;
    }

    @Override
    public Optional<BillingMethodRow> lockDueDeletion(int maxAttempts, LocalDateTime now) {
        return methods.values().stream()
                .filter(m -> m.deletedAt == null
                        && m.deleteRequestedAt != null
                        && m.cipher != null
                        && m.deleteAttempts < maxAttempts
                        && free(m.leaseUntil, now))
                .sorted(byLease((Method m) -> m.leaseUntil, m -> m.id))
                .findFirst()
                .map(InMemorySubscriptionMapper::row);
    }

    @Override
    public void leaseBillingMethod(long id, LocalDateTime until) {
        methods.get(id).leaseUntil = until;
    }

    @Override
    public void countDeleteAttempt(long id, LocalDateTime now) {
        methods.get(id).deleteAttempts++;
    }

    // ---------------------------------------------------------------- 결제 실패 안내

    @Override
    public void insertNotice(long subscriptionId, int sequenceNo, NoticeKind kind, LocalDateTime now) {
        boolean exists = notices.values().stream()
                .anyMatch(n ->
                        n.subscriptionId == subscriptionId && n.sequenceNo == sequenceNo && n.kind.equals(kind.name()));
        if (exists) {
            return;
        }
        Notice n = new Notice();
        n.id = ++sequence;
        n.subscriptionId = subscriptionId;
        n.sequenceNo = sequenceNo;
        n.kind = kind.name();
        n.nextAttemptAt = now;
        n.createdAt = now;
        notices.put(n.id, n);
    }

    @Override
    public Optional<NoticeRow> lockDueNotice(LocalDateTime now) {
        return notices.values().stream()
                .filter(n -> n.status.equals("PENDING") && !n.nextAttemptAt.isAfter(now) && free(n.leaseUntil, now))
                .sorted(Comparator.comparing((Notice n) -> n.nextAttemptAt).thenComparingLong(n -> n.id))
                .findFirst()
                .map(n -> new NoticeRow(n.id, n.subscriptionId, n.sequenceNo, n.kind, n.attempts, n.createdAt));
    }

    @Override
    public void leaseNotice(long id, LocalDateTime until) {
        notices.get(id).leaseUntil = until;
    }

    @Override
    public Optional<NoticeTarget> noticeTarget(long subscriptionId) {
        Sub s = subscriptions.get(subscriptionId);
        if (s == null) {
            return Optional.empty();
        }
        Method method = s.billingMethodId == null ? null : methods.get(s.billingMethodId);
        boolean otherLive =
                subscriptions.values().stream().anyMatch(o -> o.memberId == s.memberId && o.id != s.id && live(o));
        return Optional.of(new NoticeTarget(
                s.memberId,
                memberStatus.getOrDefault(s.memberId, "ACTIVE"),
                emailOf(s.memberId),
                s.status,
                s.endReason,
                s.cancelScheduled,
                s.nextBillingAt,
                s.benefitUntil,
                method == null ? null : method.last4,
                otherLive));
    }

    @Override
    public int finishNotice(long id, String status, String resultCode, LocalDateTime now) {
        Notice n = notices.get(id);
        if (!n.status.equals("PENDING")) {
            return 0;
        }
        n.status = status;
        n.resultCode = resultCode;
        n.finishedAt = now;
        return 1;
    }

    @Override
    public void retryNotice(long id, LocalDateTime nextAttemptAt, LocalDateTime now) {
        Notice n = notices.get(id);
        if (n.status.equals("PENDING")) {
            n.attempts++;
            n.nextAttemptAt = nextAttemptAt;
        }
    }

    @Override
    public void insertConsent(long memberId, String termsVersion, LocalDateTime now) {
        consents.add(memberId + ":" + termsVersion);
    }
}
