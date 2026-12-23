package com.agrihungry.subscription.support;

import com.agrihungry.subscription.gateway.FakePaymentGateway;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 가짜 결제사를 감싸 호출을 세고, 지정한 결과가 있으면 그것을 돌려준다({@code null}이면 가짜 결제사의 결과). */
public class ScriptedGateway implements PaymentGateway {

    public GatewayResult<IssuedBillingKey> issueResult;
    public GatewayResult<ApprovedPayment> approveResult;
    public GatewayResult<Void> cancelResult;
    public GatewayResult<Void> deleteResult;
    /** 있으면 빌링키 삭제 호출이 이 예외를 던진다. */
    public RuntimeException deleteFailure;

    public GatewayResult<Optional<PaymentSnapshot>> findResult;
    /** 승인 호출 때 실행한다(시간이 흐르는 상황). */
    public Runnable onApprove = () -> {};

    public final List<Charge> charges = new ArrayList<>();
    public final List<String> cancels = new ArrayList<>();
    public final List<String> deletedKeys = new ArrayList<>();
    public final List<String> lookups = new ArrayList<>();

    private final FakePaymentGateway fake;

    public ScriptedGateway(FakePaymentGateway fake) {
        this.fake = fake;
    }

    @Override
    public GatewayResult<IssuedBillingKey> issueBillingKey(String authKey, String customerKey) {
        return issueResult != null ? issueResult : fake.issueBillingKey(authKey, customerKey);
    }

    @Override
    public GatewayResult<ApprovedPayment> approve(Charge charge) {
        charges.add(charge);
        onApprove.run();
        return approveResult != null ? approveResult : fake.approve(charge);
    }

    @Override
    public GatewayResult<Void> cancel(String paymentKey, String reason, String idempotencyKey) {
        cancels.add(idempotencyKey);
        return cancelResult != null ? cancelResult : fake.cancel(paymentKey, reason, idempotencyKey);
    }

    @Override
    public GatewayResult<Void> deleteBillingKey(String billingKey) {
        deletedKeys.add(billingKey);
        if (deleteFailure != null) {
            throw deleteFailure;
        }
        return deleteResult != null ? deleteResult : fake.deleteBillingKey(billingKey);
    }

    @Override
    public GatewayResult<Optional<PaymentSnapshot>> findByOrderId(String orderId) {
        lookups.add(orderId);
        return findResult != null ? findResult : fake.findByOrderId(orderId);
    }
}
