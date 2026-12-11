package com.agrihungry.subscription.controller;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.dto.ChangePaymentMethodRequest;
import com.agrihungry.subscription.dto.StartSubscriptionRequest;
import com.agrihungry.subscription.dto.SubscriptionResponses.BillingAuth;
import com.agrihungry.subscription.dto.SubscriptionResponses.MySubscription;
import com.agrihungry.subscription.dto.SubscriptionResponses.Payments;
import com.agrihungry.subscription.dto.SubscriptionResponses.Plan;
import com.agrihungry.subscription.service.SubscriptionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 유료 구독 API(EXP-subscription 실험). 요금제 안내만 공개이고 나머지는 본인 전용이며 공용 캐시를 금지한다. 계약은 {@code docs/subscription/subscription-contract.md}.
 */
@RestController
@RequestMapping("/api/v1/subscription")
@RequiredArgsConstructor
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "true")
public class SubscriptionController {

    private final SubscriptionService subscriptions;

    @GetMapping("/plan")
    public Plan plan() {
        return subscriptions.plan();
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> mine(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(HttpStatus.OK, subscriptions.view(member.memberId()));
    }

    @GetMapping("/payments")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Payments> payments(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(HttpStatus.OK, subscriptions.payments(member.memberId()));
    }

    /** 카드만 바꾼다. 결제하지 않는다. */
    @PutMapping("/payment-method")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> changePaymentMethod(
            @AuthenticationPrincipal AuthenticatedMember member,
            @Valid @RequestBody ChangePaymentMethodRequest request) {
        return noStore(HttpStatus.OK, subscriptions.changeCard(member.memberId(), request.authKey()));
    }

    @PostMapping("/billing-auth")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<BillingAuth> billingAuth(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(HttpStatus.OK, subscriptions.billingAuth(member.memberId()));
    }

    /** 201: 구독 시작. 202: 첫 결제 결과를 확인 중({@code PENDING}). */
    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> start(
            @AuthenticationPrincipal AuthenticatedMember member, @Valid @RequestBody StartSubscriptionRequest request) {
        MySubscription started = subscriptions.start(member.memberId(), request.authKey(), request.termsVersion());
        return noStore("PENDING".equals(started.status()) ? HttpStatus.ACCEPTED : HttpStatus.CREATED, started);
    }

    @PostMapping("/cancel")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> cancel(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(HttpStatus.OK, subscriptions.cancel(member.memberId()));
    }

    @PostMapping("/resume")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> resume(@AuthenticationPrincipal AuthenticatedMember member) {
        return noStore(HttpStatus.OK, subscriptions.resume(member.memberId()));
    }

    /** 200: 환불 완료. 202: 환불 결과를 확인 중({@code REFUNDING}). */
    @PostMapping("/refund")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MySubscription> refund(@AuthenticationPrincipal AuthenticatedMember member) {
        MySubscription refunded = subscriptions.refund(member.memberId());
        return noStore("REFUNDING".equals(refunded.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK, refunded);
    }

    private static <T> ResponseEntity<T> noStore(HttpStatus status, T body) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(body);
    }
}
