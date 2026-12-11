package com.agrihungry.subscription.gateway;

import com.agrihungry.subscription.config.SubscriptionProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
 *   <li>2xx이고 필요한 값이 있으면 성공. 4xx이고 {@code {code}}가 있으면 확정 거절. 그 밖(전송 오류, 5xx, redirect, 읽을 수 없는 응답, 408·429, 처리 중·이미 처리됨 코드)은
 *       결과 불명이다.
 *   <li>확정 거절 중 401, 키·계약·요청 형식 코드, 카드·결제 건의 사유({@link #PAYMENT_REASON_PREFIXES})가 아닌 403은 결제사 설정 문제({@code providerFault})로 나누고 ERROR로 남긴다.
 *   <li>응답 제한은 승인만 길고(기본 65초) 나머지는 짧다(기본 15초).
 *   <li>다시 보내지 않는다. 모든 POST에 {@code Idempotency-Key}를 붙인다.
 *   <li>빌링키는 경로에 들어가므로 URL과 예외 메시지를 로그에 남기지 않는다. 오류 응답은 코드만 읽는다.
 * </ul>
 */
@Slf4j
public class TossPaymentGateway implements PaymentGateway {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern ERROR_CODE = Pattern.compile("[A-Z0-9_]{1,100}");

    /** 4xx지만 요청한 일이 이미 되었거나 되고 있을 수 있는 코드. 조회로 확인해야 한다. */
    private static final Set<String> INDETERMINATE_CODES = Set.of(
            "IDEMPOTENT_REQUEST_PROCESSING",
            "ALREADY_PROCESSED_PAYMENT",
            "ALREADY_CANCELED_PAYMENT",
            "DUPLICATED_ORDER_ID");

    /** 회원의 카드와 무관한 거절. */
    private static final Set<String> PROVIDER_FAULT_CODES = Set.of(
            "UNAUTHORIZED_KEY",
            "INVALID_API_KEY",
            "INCORRECT_BASIC_AUTH_FORMAT",
            "FORBIDDEN_REQUEST",
            "NOT_SUPPORTED_METHOD",
            "INVALID_REQUEST",
            "INVALID_BILL_KEY_REQUEST",
            "NOT_MATCHES_CUSTOMER_KEY");

    /** 403이어도 회원의 카드나 그 결제 건의 사유인 코드의 접두어(한도·잔액, 취소 불가 등). */
    private static final List<String> PAYMENT_REASON_PREFIXES =
            List.of("REJECT_", "INVALID_", "EXCEED_", "NOT_CANCELABLE_", "NOT_AVAILABLE_");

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
                body -> "CANCELED".equals(text(body, "status")) ? Boolean.TRUE : null);
        return withoutValue(result);
    }

    @Override
    public GatewayResult<Void> deleteBillingKey(String billingKey) {
        // 성공 응답은 빈 본문이다.
        GatewayResult<Boolean> result = call(
                http, "delete-billing-key", HttpMethod.DELETE, "/v1/billing/" + segment(billingKey), null, null, null);
        if (result instanceof GatewayResult.Declined<Boolean> declined
                && ("ALREADY_REMOVED_BILLING_KEY".equals(declined.code())
                        || "NOT_FOUND_BILLING".equals(declined.code()))) {
            return new GatewayResult.Success<>(null);
        }
        return withoutValue(result);
    }

    @Override
    public GatewayResult<Optional<PaymentSnapshot>> findByOrderId(String orderId) {
        GatewayResult<Optional<PaymentSnapshot>> result = call(
                http, "find-by-order", HttpMethod.GET, "/v1/payments/orders/" + segment(orderId), null, null, body -> {
                    String paymentKey = text(body, "paymentKey");
                    String status = text(body, "status");
                    return paymentKey == null || status == null
                            ? null
                            : Optional.of(new PaymentSnapshot(paymentKey, status, instant(body, "approvedAt")));
                });
        if (result instanceof GatewayResult.Declined<Optional<PaymentSnapshot>> declined
                && "NOT_FOUND_PAYMENT".equals(declined.code())) {
            return new GatewayResult.Success<>(Optional.empty());
        }
        return result;
    }

    /**
     * @param payload JSON 본문. 없으면 {@code null}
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
                return value == null ? unknown(operation, "UNEXPECTED_BODY") : new GatewayResult.Success<>(value);
            }
            if (status >= 400 && status < 500 && status != 408 && status != 429) {
                String code = text(JSON.readTree(reply.body()), "code");
                if (code != null && ERROR_CODE.matcher(code).matches() && !INDETERMINATE_CODES.contains(code)) {
                    boolean providerFault = providerFault(status, code);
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
            return unknown(operation, "HTTP_" + status);
        } catch (RuntimeException e) {
            // 메시지에는 URL(빌링키)이 들어 있을 수 있어 남기지 않는다.
            return unknown(operation, e.getClass().getSimpleName());
        }
    }

    private static boolean providerFault(int status, String code) {
        return status == 401
                || PROVIDER_FAULT_CODES.contains(code)
                || (status == 403 && PAYMENT_REASON_PREFIXES.stream().noneMatch(code::startsWith));
    }

    private static <T> GatewayResult<T> unknown(String operation, String reason) {
        log.warn("toss result unknown. op={} reason={}", operation, reason);
        return new GatewayResult.Unknown<>(reason);
    }

    private static GatewayResult<Void> withoutValue(GatewayResult<Boolean> result) {
        return switch (result) {
            case GatewayResult.Success<Boolean> ignored -> new GatewayResult.Success<>(null);
            case GatewayResult.Declined<Boolean> declined ->
                new GatewayResult.Declined<>(declined.code(), declined.providerFault());
            case GatewayResult.Unknown<Boolean> unknown -> new GatewayResult.Unknown<>(unknown.reason());
        };
    }

    private static String segment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() && !value.stringValue().isBlank() ? value.stringValue() : null;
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
