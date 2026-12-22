package com.agrihungry.subscription.gateway;

import com.agrihungry.subscription.config.SubscriptionProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스페이먼츠 자동결제(2026-12-11 공식 문서 기준).
 *
 * <ul>
 *   <li>2xx이고 필요한 값이 있으면 성공. 4xx이고 {@code {code}}가 있으면 확정 거절. 그 밖(전송 오류, 5xx, redirect, 읽을 수 없는 응답, 408·409·429, 처리 중·결과를 모르는
 *       코드)은 결과 불명이다.
 *   <li>확정 거절 중 회원의 카드와 무관한 것은 {@code providerFault}로 나누고 ERROR로 남긴다. 코드 목록과 갈래는 {@link PaymentErrorCodes}에 있다.
 *   <li>응답 제한은 승인만 길고(기본 65초) 나머지는 짧다(기본 15초).
 *   <li>다시 보내지 않는다. 모든 POST에 {@code Idempotency-Key}를 붙인다.
 *   <li>빌링키는 경로에 들어가므로 URL과 예외 메시지를 로그에 남기지 않는다. 오류 응답은 코드만 읽는다.
 * </ul>
 */
@Slf4j
public class TossPaymentGateway implements PaymentGateway {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z0-9_]{1,100}");

    private final String baseUrl;
    private final String authorization;
    private final RestClient approval;
    private final RestClient http;

    public TossPaymentGateway(SubscriptionProperties.Toss toss) {
        this.baseUrl = toss.baseUrl().replaceAll("/+$", "");
        this.authorization = "Basic "
                + Base64.getEncoder().encodeToString((toss.secretKey() + ":").getBytes(StandardCharsets.UTF_8));
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(toss.connectTimeout())
                // 키가 다른 주소로 가지 않게 한다.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.approval = restClient(client, toss.responseTimeout());
        this.http = restClient(client, toss.shortResponseTimeout());
    }

    private static RestClient restClient(HttpClient client, Duration readTimeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public GatewayResult<IssuedBillingKey> issueBillingKey(String authKey, String customerKey) {
        return call(
                http,
                "issue",
                HttpMethod.POST,
                "/v1/billing/authorizations/issue",
                Map.of("authKey", authKey, "customerKey", customerKey),
                UUID.randomUUID().toString(),
                PaymentErrorCodes::providerFault,
                body -> {
                    String billingKey = text(body, "billingKey");
                    if (billingKey == null) {
                        return null;
                    }
                    String number = text(body.path("card"), "number");
                    return new IssuedBillingKey(
                            billingKey,
                            text(body.path("card"), "issuerCode"),
                            number == null ? null : number.substring(Math.max(0, number.length() - 4)));
                });
    }

    @Override
    public GatewayResult<ApprovedPayment> approve(Charge charge) {
        return call(
                approval,
                "approve",
                HttpMethod.POST,
                "/v1/billing/" + segment(charge.billingKey()),
                Map.of(
                        "amount", charge.amount(),
                        "customerKey", charge.customerKey(),
                        "orderId", charge.orderId(),
                        "orderName", charge.orderName()),
                charge.idempotencyKey(),
                (status, code) -> PaymentErrorCodes.approval(code) == PaymentErrorCodes.Approval.NOT_MEMBER_FAULT,
                body -> {
                    String paymentKey = text(body, "paymentKey");
                    return paymentKey != null && "DONE".equals(text(body, "status"))
                            ? new ApprovedPayment(paymentKey, instant(body, "approvedAt"))
                            : null;
                });
    }

    @Override
    public GatewayResult<Void> cancel(String paymentKey, String reason, String idempotencyKey) {
        GatewayResult<Boolean> result = call(
                http,
                "cancel",
                HttpMethod.POST,
                "/v1/payments/" + segment(paymentKey) + "/cancel",
                Map.of("cancelReason", reason),
                idempotencyKey,
                PaymentErrorCodes::providerFault,
                body -> "CANCELED".equals(text(body, "status")) ? Boolean.TRUE : null);
        return withoutValue(result);
    }

    @Override
    public GatewayResult<Void> deleteBillingKey(String billingKey) {
        // 성공 응답은 빈 본문이다.
        GatewayResult<Boolean> result = call(
                http,
                "delete-billing-key",
                HttpMethod.DELETE,
                "/v1/billing/" + segment(billingKey),
                null,
                null,
                (status, code) ->
                        !PaymentErrorCodes.billingKeyGone(code) && PaymentErrorCodes.providerFault(status, code),
                null);
        if (result instanceof GatewayResult.Declined<Boolean> declined
                && PaymentErrorCodes.billingKeyGone(declined.code())) {
            if (!"ALREADY_REMOVED_BILLING_KEY".equals(declined.code())) {
                log.warn("toss has no such billing key; treated as deleted. code={}", declined.code());
            }
            return new GatewayResult.Success<>(null);
        }
        return withoutValue(result);
    }

    @Override
    public GatewayResult<Optional<PaymentSnapshot>> findByOrderId(String orderId) {
        GatewayResult<Optional<PaymentSnapshot>> result = call(
                http,
                "find-by-order",
                HttpMethod.GET,
                "/v1/payments/orders/" + segment(orderId),
                null,
                null,
                PaymentErrorCodes::providerFault,
                body -> {
                    String paymentKey = text(body, "paymentKey");
                    String status = text(body, "status");
                    return paymentKey == null || status == null
                            ? null
                            : Optional.of(new PaymentSnapshot(
                                    paymentKey, status, instant(body, "approvedAt"), errorCode(body.path("failure"))));
                });
        if (result instanceof GatewayResult.Declined<Optional<PaymentSnapshot>> declined
                && "NOT_FOUND_PAYMENT".equals(declined.code())) {
            return new GatewayResult.Success<>(Optional.empty());
        }
        return result;
    }

    /**
     * @param payload JSON 본문. 없으면 {@code null}
     * @param merchantFault (HTTP 상태, 코드)의 확정 거절이 회원 카드와 무관한가
     * @param parser 2xx 본문에서 값을 읽는다. 필요한 값이 없으면 {@code null}을 돌려준다(결과 불명). {@code null}이면 본문을 읽지 않고 {@code TRUE}
     */
    @SuppressWarnings("unchecked")
    private <T> GatewayResult<T> call(
            RestClient client,
            String operation,
            HttpMethod method,
            String path,
            Map<String, Object> payload,
            String idempotencyKey,
            BiPredicate<Integer, String> merchantFault,
            Function<JsonNode, T> parser) {
        try {
            RestClient.RequestBodySpec request = client.method(method)
                    .uri(URI.create(baseUrl + path))
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .accept(MediaType.APPLICATION_JSON);
            if (idempotencyKey != null) {
                request.header("Idempotency-Key", idempotencyKey);
            }
            if (payload != null) {
                // byte[]로 넘겨 DEBUG 로그에 내용이 찍히지 않게 한다.
                request.contentType(MediaType.APPLICATION_JSON).body(JSON.writeValueAsBytes(payload));
            }
            Reply reply = request.exchange((sent, response) -> new Reply(
                    response.getStatusCode().value(), response.getBody().readAllBytes()));
            int status = reply.status();
            if (status >= 200 && status < 300) {
                T value = parser == null ? (T) Boolean.TRUE : parser.apply(JSON.readTree(reply.body()));
                return value == null
                        ? unknown(operation, "UNEXPECTED_BODY", false)
                        : new GatewayResult.Success<>(value);
            }
            if (status >= 400 && status < 500 && status != 408 && status != 409 && status != 429) {
                String code = errorCode(JSON.readTree(reply.body()));
                if (code != null && !PaymentErrorCodes.indeterminate(code)) {
                    boolean providerFault = merchantFault.test(status, code);
                    if (providerFault) {
                        log.error(
                                "toss rejected the request; check keys and contract. op={} status={} code={}",
                                operation,
                                status,
                                code);
                    } else {
                        log.warn("toss declined. op={} status={} code={}", operation, status, code);
                    }
                    return new GatewayResult.Declined<>(code, providerFault);
                }
            }
            return unknown(operation, "HTTP_" + status, status >= 500 || status == 408 || status == 429);
        } catch (RuntimeException e) {
            // 메시지에는 URL(빌링키)이 들어 있을 수 있어 남기지 않는다.
            return unknown(operation, e.getClass().getSimpleName(), true);
        }
    }

    private static <T> GatewayResult<T> unknown(String operation, String reason, boolean outage) {
        log.warn("toss result unknown. op={} reason={}", operation, reason);
        return new GatewayResult.Unknown<>(reason, outage);
    }

    private static GatewayResult<Void> withoutValue(GatewayResult<Boolean> result) {
        return switch (result) {
            case GatewayResult.Success<Boolean> ignored -> new GatewayResult.Success<>(null);
            case GatewayResult.Declined<Boolean> declined ->
                new GatewayResult.Declined<>(declined.code(), declined.providerFault());
            case GatewayResult.Unknown<Boolean> unknown ->
                new GatewayResult.Unknown<>(unknown.reason(), unknown.outage());
        };
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() && !value.stringValue().isBlank() ? value.stringValue() : null;
    }

    /** {@code code} 필드. 코드 모양이 아니면 {@code null}. */
    private static String errorCode(JsonNode node) {
        String code = text(node, "code");
        return code != null && ERROR_CODE.matcher(code).matches() ? code : null;
    }

    /** 읽을 수 없으면 {@code null}. 시각 하나 때문에 성공한 결제를 놓치지 않는다. */
    private static Instant instant(JsonNode node, String field) {
        String value = text(node, field);
        try {
            return value == null ? null : OffsetDateTime.parse(value).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private record Reply(int status, byte[] body) {}

    @Override
    public String toString() {
        return "TossPaymentGateway[]";
    }
}
