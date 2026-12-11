package com.agrihungry.subscription.controller;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.subscription.config.SubscriptionProperties;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 구독이 꺼져 있을 때(기본) 같은 경로를 맡는다. 인증·본문을 보지 않고 항상 503 {@code SUBSCRIPTION_UNAVAILABLE}이다. */
@Hidden
@RestController
@RequestMapping("/api/v1/subscription")
@ConditionalOnProperty(name = SubscriptionProperties.ENABLED_PROPERTY, havingValue = "false", matchIfMissing = true)
public class SubscriptionDisabledController {

    @GetMapping({"", "/plan", "/payments"})
    public void read() {
        throw new BusinessException(ErrorCode.SUBSCRIPTION_UNAVAILABLE);
    }

    @PostMapping({"", "/billing-auth", "/cancel", "/resume", "/refund"})
    public void write() {
        throw new BusinessException(ErrorCode.SUBSCRIPTION_UNAVAILABLE);
    }

    @PutMapping("/payment-method")
    public void replace() {
        throw new BusinessException(ErrorCode.SUBSCRIPTION_UNAVAILABLE);
    }
}
