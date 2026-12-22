package com.agrihungry.subscription.controller;

import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.ProblemDetails;
import com.agrihungry.subscription.config.SubscriptionProperties;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 구독이 꺼져 있을 때(기본) 같은 경로를 맡는다. 인증·본문을 보지 않고 항상 503 {@code SUBSCRIPTION_UNAVAILABLE}이다.
 *
 * <p>꺼 둔 기능에 대한 예상된 응답이고 인증 없이 부를 수 있으므로 예외를 던지지 않는다. 던지면 5xx라서 요청마다 ERROR와 스택 트레이스가 남는다.
 */
@Hidden
@RestController
@RequestMapping("/api/v1/subscription")
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "false", matchIfMissing = true)
public class SubscriptionDisabledController {

    @GetMapping({"", "/plan", "/payments"})
    public ResponseEntity<ProblemDetail> read(HttpServletRequest request) {
        return unavailable(request);
    }

    @PostMapping({"", "/billing-auth", "/cancel", "/resume", "/refund"})
    public ResponseEntity<ProblemDetail> write(HttpServletRequest request) {
        return unavailable(request);
    }

    @PutMapping("/payment-method")
    public ResponseEntity<ProblemDetail> replace(HttpServletRequest request) {
        return unavailable(request);
    }

    private static ResponseEntity<ProblemDetail> unavailable(HttpServletRequest request) {
        ProblemDetail problem = ProblemDetails.of(ErrorCode.SUBSCRIPTION_UNAVAILABLE, null, request.getRequestURI());
        return ResponseEntity.status(problem.getStatus()).body(problem);
    }
}
