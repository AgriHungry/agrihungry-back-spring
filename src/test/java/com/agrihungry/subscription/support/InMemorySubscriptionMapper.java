package com.agrihungry.subscription.support;

import com.agrihungry.subscription.mapper.SubscriptionMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
    }

    public static class Payment {
        public long id;
        public long subscriptionId;
        public int sequenceNo;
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
    }

    public final Map<Long, Sub> subscriptions = new LinkedHashMap<>();
    public final Map<Long, Method> methods = new LinkedHashMap<>();
    public final Map<Long, Payment> payments = new LinkedHashMap<>();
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
                s.cancelScheduled);
    }

    private static BillingMethodRow row(Method m) {
        return new BillingMethodRow(
                m.id, m.memberId, m.customerKey, m.cipher, m.issuerCode, m.last4, m.deleteRequestedAt, m.deletedAt);
    }

    private static PaymentRow row(Payment p) {
        return new PaymentRow(p.id, p.orderNo, p.status, p.paymentKey, p.approvedAt, p.paidHoldUntil, p.paidUsedAt);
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
        s.cancelScheduled = true;
        s.nextBillingAt = null;
    }

    @Override
    public void resume(long id, LocalDateTime now) {
        Sub s = subscriptions.get(id);
        s.cancelScheduled = false;
        s.nextBillingAt = s.end;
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
            s.benefitUntil = now;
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
    public List<BillingMethodRow> pendingDeletions(long memberId) {
        return methods.values().stream()
                .filter(m -> m.memberId == memberId
                        && m.deleteRequestedAt != null
                        && m.deletedAt == null
                        && m.cipher != null)
                .map(InMemorySubscriptionMapper::row)
                .toList();
    }

    @Override
    public void markDeleted(long id, LocalDateTime now) {
        Method m = methods.get(id);
        m.deletedAt = now;
        m.cipher = null;
    }

    @Override
    public void insertPayment(long subscriptionId, int sequenceNo, String orderNo, int amount, LocalDateTime now) {
        Payment p = new Payment();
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

    private Optional<Payment> inFlight(String orderNo) {
        return payments.values().stream()
                .filter(p -> p.orderNo.equals(orderNo) && (p.status.equals("REQUESTED") || p.status.equals("UNKNOWN")))
                .findFirst();
    }

    @Override
    public void succeed(String orderNo, String paymentKey, LocalDateTime approvedAt, LocalDateTime now) {
        inFlight(orderNo).ifPresent(p -> {
            p.status = "SUCCEEDED";
            p.paymentKey = paymentKey;
            p.approvedAt = approvedAt;
        });
    }

    @Override
    public void fail(String orderNo, String failureCode, LocalDateTime now) {
        inFlight(orderNo).ifPresent(p -> {
            p.status = "FAILED";
            p.failureCode = failureCode;
        });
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
        Payment p = payments.get(id);
        if (p.paidUsedAt == null) {
            p.paidUsedAt = now;
        }
    }

    @Override
    public void requestRefund(long id, LocalDateTime now) {
        payments.get(id).refundRequestedAt = now;
    }

    @Override
    public void declineRefund(long id, String failureCode, LocalDateTime now) {
        Payment p = payments.get(id);
        p.refundRequestedAt = null;
        p.failureCode = failureCode;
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
    public void insertConsent(long memberId, String termsVersion, LocalDateTime now) {
        consents.add(memberId + ":" + termsVersion);
    }
}
