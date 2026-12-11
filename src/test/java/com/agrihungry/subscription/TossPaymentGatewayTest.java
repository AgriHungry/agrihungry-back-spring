package com.agrihungry.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.agrihungry.subscription.config.SubscriptionProperties;
import com.agrihungry.subscription.gateway.GatewayResult;
import com.agrihungry.subscription.gateway.PaymentGateway.ApprovedPayment;
import com.agrihungry.subscription.gateway.PaymentGateway.Charge;
import com.agrihungry.subscription.gateway.PaymentGateway.IssuedBillingKey;
import com.agrihungry.subscription.gateway.PaymentGateway.PaymentSnapshot;
import com.agrihungry.subscription.gateway.TossPaymentGateway;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** loopback 가짜 토스 서버로 경로·헤더·본문과 성공·거절·결과 불명 구분, 비밀 값이 로그에 없음을 본다. 실제 토스를 부르지 않는다. */
@ExtendWith(OutputCaptureExtension.class)
class TossPaymentGatewayTest {

    private static final String SECRET = "test_sk_SECRETVALUE";
    private static final String BILLING_KEY = "BILLINGKEYVALUE=";
    private static final String AUTH_KEY = "bln_AUTHKEYVALUE";
    private static final String CUSTOMER_KEY = "agm_CUSTOMERKEYVALUE000000";
    private static final String CARD = "43301234****567*";

    private record Request(String method, String path, String authorization, String idempotencyKey, String body) {
        JsonNode json() {
            return JsonMapper.builder().build().readTree(body);
        }
    }

    private HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = "";
    private volatile Duration delay = Duration.ZERO;
    private Level previous;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
        Logger spring = (Logger) LoggerFactory.getLogger("org.springframework");
        previous = spring.getLevel();
        // 라이브러리의 DEBUG 로그에도 비밀 값이 없어야 한다.
        spring.setLevel(Level.DEBUG);
    }

    @AfterEach
    void stop() {
        ((Logger) LoggerFactory.getLogger("org.springframework")).setLevel(previous);
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.add(new Request(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private TossPaymentGateway gateway(Duration responseTimeout) {
        return new TossPaymentGateway(new SubscriptionProperties.Toss(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                SECRET,
                Duration.ofSeconds(1),
                responseTimeout,
                Duration.ofSeconds(5)));
    }

    private TossPaymentGateway gateway() {
        return gateway(Duration.ofSeconds(5));
    }

    private static Charge charge() {
        return new Charge(BILLING_KEY, CUSTOMER_KEY, "sub-1-1-100", "agrimate 플러스", 990, "sub-1-1-100");
    }

    private void reply(int status, String body) {
        this.status = status;
        this.body = body;
    }

    private static void assertNoSecrets(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain("SECRETVALUE")
                .doesNotContain(Base64.getEncoder().encodeToString((SECRET + ":").getBytes(StandardCharsets.UTF_8)))
                .doesNotContain("BILLINGKEYVALUE")
                .doesNotContain("AUTHKEYVALUE")
                .doesNotContain("CUSTOMERKEYVALUE")
                .doesNotContain(CARD);
    }

    @Test
    @DisplayName("빌링키 발급: 경로·Basic 헤더·멱등키·본문을 보내고 빌링키와 카드 끝 4자리를 읽는다")
    void issue(CapturedOutput output) {
        reply(
                200,
                "{\"billingKey\":\"" + BILLING_KEY + "\",\"customerKey\":\"" + CUSTOMER_KEY
                        + "\",\"card\":{\"issuerCode\":\"61\",\"number\":\"" + CARD + "\"}}");

        var result = gateway().issueBillingKey(AUTH_KEY, CUSTOMER_KEY);

        assertThat(result).isEqualTo(new GatewayResult.Success<>(new IssuedBillingKey(BILLING_KEY, "61", "567*")));
        Request sent = requests.getFirst();
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.path()).isEqualTo("/v1/billing/authorizations/issue");
        assertThat(sent.authorization())
                .isEqualTo(
                        "Basic " + Base64.getEncoder().encodeToString((SECRET + ":").getBytes(StandardCharsets.UTF_8)));
        assertThat(sent.idempotencyKey()).isNotBlank().hasSizeLessThanOrEqualTo(300);
        assertThat(sent.json().path("authKey").stringValue()).isEqualTo(AUTH_KEY);
        assertThat(sent.json().path("customerKey").stringValue()).isEqualTo(CUSTOMER_KEY);
        assertNoSecrets(output);
    }

    @Test
    @DisplayName("자동결제 승인: 빌링키 경로·멱등키·본문을 보내고 결제 키와 승인 시각을 읽는다")
    void approve(CapturedOutput output) {
        reply(200, "{\"paymentKey\":\"pk_1\",\"status\":\"DONE\",\"approvedAt\":\"2026-12-11T10:00:00+09:00\"}");

        var result = gateway().approve(charge());

        assertThat(result)
                .isEqualTo(new GatewayResult.Success<>(
                        new ApprovedPayment("pk_1", Instant.parse("2026-12-11T01:00:00Z"))));
        Request sent = requests.getFirst();
        assertThat(sent.path()).isEqualTo("/v1/billing/" + BILLING_KEY);
        assertThat(sent.idempotencyKey()).isEqualTo("sub-1-1-100");
        assertThat(sent.json().path("amount").asInt()).isEqualTo(990);
        assertThat(sent.json().path("orderId").stringValue()).isEqualTo("sub-1-1-100");
        assertThat(sent.json().path("orderName").stringValue()).isEqualTo("agrimate 플러스");
        assertThat(sent.json().path("customerKey").stringValue()).isEqualTo(CUSTOMER_KEY);
        assertNoSecrets(output);
    }

    @ParameterizedTest(name = "{0} {1} → 거절={2}")
    @CsvSource(
            delimiter = '|',
            value = {
                "400|{\"code\":\"REJECT_CARD_PAYMENT\",\"message\":\"m\"}|true",
                "401|{\"code\":\"UNAUTHORIZED_KEY\",\"message\":\"m\"}|true",
                "403|{\"code\":\"REJECT_ACCOUNT_PAYMENT\",\"message\":\"m\"}|true",
                "400|{\"code\":\"ALREADY_PROCESSED_PAYMENT\",\"message\":\"m\"}|false",
                "400|{\"code\":\"DUPLICATED_ORDER_ID\",\"message\":\"m\"}|false",
                "409|{\"code\":\"IDEMPOTENT_REQUEST_PROCESSING\",\"message\":\"m\"}|false",
                "429|{\"code\":\"TOO_MANY\",\"message\":\"m\"}|false",
                "400|not json|false",
                "400|{}|false",
                "500|{\"code\":\"FAILED_INTERNAL_SYSTEM_PROCESSING\",\"message\":\"m\"}|false",
                "503|{}|false",
                "302|{}|false",
                "200|{\"status\":\"DONE\"}|false",
                "200|{\"paymentKey\":\"pk\",\"status\":\"ABORTED\"}|false",
                "200|not json|false"
            })
    void classifiesApproval(int status, String body, boolean declined) {
        reply(status, body);

        var result = gateway().approve(charge());

        assertThat(result).isInstanceOf(declined ? GatewayResult.Declined.class : GatewayResult.Unknown.class);
        // 다시 보내지 않는다.
        assertThat(requests).hasSize(1);
    }

    @Test
    @DisplayName("응답 시간 초과와 연결 실패는 결과 불명이며 로그에 빌링키가 없다")
    void transportFailuresAreUnknown(CapturedOutput output) throws IOException {
        delay = Duration.ofSeconds(2);
        assertThat(gateway(Duration.ofMillis(200)).approve(charge())).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(requests).hasSize(1);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        TossPaymentGateway unreachable = new TossPaymentGateway(new SubscriptionProperties.Toss(
                "http://127.0.0.1:" + closedPort,
                SECRET,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                Duration.ofSeconds(1)));
        assertThat(unreachable.approve(charge())).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(unreachable.deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Unknown.class);
        assertNoSecrets(output);
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
        // 실측한 코드(계약 문서 6장)
        "403, REJECT_CARD_PAYMENT, CARD",
        "403, REJECT_CARD_COMPANY, CARD",
        "403, FORBIDDEN_REQUEST, MERCHANT",
        "400, INVALID_REJECT_CARD, CARD",
        "400, EXCEED_MAX_AMOUNT, CARD",
        "400, INVALID_STOPPED_CARD, CARD",
        "400, INVALID_CARD_EXPIRATION, CARD",
        "400, NOT_SUPPORTED_CARD_TYPE, CARD",
        "400, NOT_AVAILABLE_PAYMENT, CARD",
        "400, PROVIDER_ERROR, UNKNOWN",
        "400, INVALID_REQUEST, MERCHANT",
        "400, NOT_SUPPORTED_METHOD, MERCHANT",
        "400, NOT_MATCHES_CUSTOMER_KEY, CARD",
        "400, ALREADY_REMOVED_BILLING_KEY, CARD",
        "400, DUPLICATED_ORDER_ID, UNKNOWN",
        "500, FAILED_INTERNAL_SYSTEM_PROCESSING, UNKNOWN",
        "500, FAILED_CARD_COMPANY_RESPONSE, UNKNOWN",
        "500, UNKNOWN_PAYMENT_ERROR, UNKNOWN",
        "401, UNAUTHORIZED_KEY, MERCHANT",
        // 그 밖
        "400, INVALID_BILL_KEY_REQUEST, CARD",
        "404, NOT_FOUND_BILLING, CARD",
        "403, INVALID_PASSWORD, CARD",
        "403, EXCEED_MAX_DAILY_PAYMENT_COUNT, CARD",
        "400, ALREADY_PROCESSED_PAYMENT, UNKNOWN",
        "400, FAILED_SOMETHING, UNKNOWN",
        "409, SOMETHING_NEW, UNKNOWN",
        "400, SOMETHING_NEW, MERCHANT",
        "404, SOMETHING_NEW, MERCHANT",
        "401, SOMETHING_NEW, MERCHANT",
        "400, INVALID_API_KEY, MERCHANT"
    })
    @DisplayName("승인 실패는 코드로 카드 거절·결과 불명·그 밖을 나누고, 그 밖만 ERROR에 코드만 남긴다")
    void classifiesApprovalCodes(int status, String code, String expected, CapturedOutput output) {
        reply(status, "{\"code\":\"" + code + "\",\"message\":\"MESSAGEVALUE\"}");

        var result = gateway().approve(charge());

        if (expected.equals("UNKNOWN")) {
            assertThat(result).isInstanceOf(GatewayResult.Unknown.class);
        } else {
            assertThat(result).isEqualTo(new GatewayResult.Declined<>(code, expected.equals("MERCHANT")));
            assertThat(output.getAll()).contains(code);
        }
        assertThat(output.getAll().contains("ERROR")).isEqualTo(expected.equals("MERCHANT"));
        assertThat(output.getAll()).doesNotContain("MESSAGEVALUE");
        assertNoSecrets(output);
    }

    @ParameterizedTest(name = "{0} {1} → 멈춤={2}")
    @CsvSource({
        "500, FAILED_INTERNAL_SYSTEM_PROCESSING, true",
        "503, SOMETHING, true",
        "429, TOO_MANY, true",
        "400, DUPLICATED_ORDER_ID, false",
        "400, PROVIDER_ERROR, false",
        "409, IDEMPOTENT_REQUEST_PROCESSING, false"
    })
    @DisplayName("결과 불명 중 결제사가 응답하지 못하는 것만 주기 처리를 멈추게 한다")
    void marksOutage(int status, String code, boolean outage) {
        reply(status, "{\"code\":\"" + code + "\"}");

        assertThat(gateway().approve(charge()))
                .isInstanceOfSatisfying(
                        GatewayResult.Unknown.class,
                        unknown -> assertThat(unknown.outage()).isEqualTo(outage));
    }

    @Test
    @DisplayName("승인이 아닌 호출의 거절 분류: 취소 불가는 거절, 키·권한 문제는 설정 문제")
    void classifiesOtherOperations() {
        reply(403, "{\"code\":\"NOT_CANCELABLE_PAYMENT\"}");
        assertThat(gateway().cancel("pk_1", "r", "k"))
                .isEqualTo(new GatewayResult.Declined<>("NOT_CANCELABLE_PAYMENT"));
        reply(403, "{\"code\":\"FORBIDDEN_REQUEST\"}");
        assertThat(gateway().issueBillingKey(AUTH_KEY, CUSTOMER_KEY))
                .isEqualTo(new GatewayResult.Declined<>("FORBIDDEN_REQUEST", true));
    }

    @Test
    @DisplayName("승인만 긴 응답 제한을 쓰고 발급·취소·삭제·조회는 짧은 제한에 걸린다")
    void onlyApprovalWaitsLong() {
        TossPaymentGateway gateway = new TossPaymentGateway(new SubscriptionProperties.Toss(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                SECRET,
                Duration.ofSeconds(1),
                Duration.ofSeconds(5),
                Duration.ofMillis(200)));
        delay = Duration.ofMillis(800);
        reply(200, "{\"paymentKey\":\"pk_1\",\"status\":\"DONE\"}");

        assertThat(gateway.approve(charge())).isInstanceOf(GatewayResult.Success.class);
        assertThat(gateway.issueBillingKey(AUTH_KEY, CUSTOMER_KEY)).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(gateway.cancel("pk_1", "r", "k")).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(gateway.deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Unknown.class);
        assertThat(gateway.findByOrderId("sub-1-1-100")).isInstanceOf(GatewayResult.Unknown.class);
    }

    @Test
    @DisplayName("전액 취소: cancelReason만 보내고 CANCELED면 성공")
    void cancel(CapturedOutput output) {
        reply(200, "{\"paymentKey\":\"pk_1\",\"status\":\"CANCELED\"}");

        assertThat(gateway().cancel("pk_1", "구독 환불 요청", "cancel-1")).isInstanceOf(GatewayResult.Success.class);

        Request sent = requests.getFirst();
        assertThat(sent.path()).isEqualTo("/v1/payments/pk_1/cancel");
        assertThat(sent.idempotencyKey()).isEqualTo("cancel-1");
        assertThat(sent.json().path("cancelReason").stringValue()).isEqualTo("구독 환불 요청");
        assertThat(sent.json().has("cancelAmount")).isFalse();

        reply(403, "{\"code\":\"NOT_CANCELABLE_PAYMENT\",\"message\":\"m\"}");
        assertThat(gateway().cancel("pk_1", "r", "cancel-2"))
                .isEqualTo(new GatewayResult.Declined<>("NOT_CANCELABLE_PAYMENT"));
        assertNoSecrets(output);
    }

    @Test
    @DisplayName("빌링키 삭제: 빈 본문 200과 키가 없다는 코드는 성공이고, 이미 지움이 아닌 코드는 WARN")
    void deleteBillingKey(CapturedOutput output) {
        reply(200, "");
        assertThat(gateway().deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Success.class);
        assertThat(requests.getFirst().method()).isEqualTo("DELETE");
        assertThat(requests.getFirst().path()).isEqualTo("/v1/billing/" + BILLING_KEY);

        reply(400, "{\"code\":\"ALREADY_REMOVED_BILLING_KEY\",\"message\":\"m\"}");
        assertThat(gateway().deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Success.class);
        assertThat(output.getAll()).doesNotContain("treated as deleted");

        reply(404, "{\"code\":\"NOT_FOUND_BILLING\",\"message\":\"m\"}");
        assertThat(gateway().deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Success.class);
        reply(400, "{\"code\":\"INVALID_BILL_KEY_REQUEST\",\"message\":\"m\"}");
        assertThat(gateway().deleteBillingKey(BILLING_KEY)).isInstanceOf(GatewayResult.Success.class);
        assertThat(output.getAll())
                .contains("treated as deleted. code=NOT_FOUND_BILLING")
                .contains("treated as deleted. code=INVALID_BILL_KEY_REQUEST")
                .doesNotContain("ERROR");

        reply(401, "{\"code\":\"UNAUTHORIZED_KEY\",\"message\":\"m\"}");
        assertThat(gateway().deleteBillingKey(BILLING_KEY))
                .isEqualTo(new GatewayResult.Declined<>("UNAUTHORIZED_KEY", true));
        assertNoSecrets(output);
    }

    @Test
    @DisplayName("주문 번호 조회: 있으면 상태를 읽고 NOT_FOUND_PAYMENT는 빈 값")
    void findByOrderId() {
        reply(200, "{\"paymentKey\":\"pk_1\",\"status\":\"DONE\",\"approvedAt\":\"2026-12-11T10:00:00+09:00\"}");
        assertThat(gateway().findByOrderId("sub-1-1-100"))
                .isEqualTo(new GatewayResult.Success<>(
                        Optional.of(new PaymentSnapshot("pk_1", "DONE", Instant.parse("2026-12-11T01:00:00Z")))));
        assertThat(requests.getFirst().method()).isEqualTo("GET");
        assertThat(requests.getFirst().path()).isEqualTo("/v1/payments/orders/sub-1-1-100");

        reply(404, "{\"code\":\"NOT_FOUND_PAYMENT\",\"message\":\"m\"}");
        assertThat(gateway().findByOrderId("sub-1-1-100"))
                .isEqualTo(new GatewayResult.Success<>(Optional.<PaymentSnapshot>empty()));

        reply(
                200,
                "{\"paymentKey\":\"pk_2\",\"status\":\"ABORTED\",\"approvedAt\":null,"
                        + "\"failure\":{\"code\":\"NOT_SUPPORTED_CARD_TYPE\",\"message\":\"m\"}}");
        assertThat(gateway().findByOrderId("sub-1-1-100"))
                .isEqualTo(new GatewayResult.Success<>(
                        Optional.of(new PaymentSnapshot("pk_2", "ABORTED", null, "NOT_SUPPORTED_CARD_TYPE"))));
    }
}
