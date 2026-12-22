package com.agrihungry.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.chat.support.ChatApiClient;
import com.agrihungry.chat.tool.PriceTool;
import com.agrihungry.price.service.RegionItemAvailability;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI-1·AI-3 전체 흐름(SCRUM-107): 실제 로그인·MySQL(Flyway 카탈로그)·Redis·가격 서비스와 가짜 GMS. 가격 행은 <b>지어낸 값</b>이며 출처 선언은 {@code synthetic}이다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.ai.enabled=true",
            "app.ai.provider.api-key=test-key",
            "app.ai.profiles.price-chat.enabled=true",
            "app.ai.profiles.price-chat.daily-limit=3",
            "app.price.read-api.enabled=true",
            "app.price.read-api.data-origin=synthetic",
            "app.price.read-api.availability.source=service-list"
        })
class AiChatApiIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeGmsServer GMS = new FakeGmsServer();

    @DynamicPropertySource
    static void gms(DynamicPropertyRegistry registry) {
        registry.add("app.ai.provider.base-url", GMS::baseUrl);
    }

    @AfterAll
    static void closeGms() {
        GMS.close();
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private RegionItemAvailability availability;

    @Autowired
    private List<PriceTool> tools;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MutableClock clock;

    private ChatApiClient api;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        GMS.reset();
        clock.setTo(Instant.parse("2026-12-08T03:00:00Z"));
        api = new ChatApiClient(mockMvc, jdbc, redis, passwordEncoder);
        token = api.newMemberToken();
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM price_daily_actual");
        jdbc.update("DELETE FROM ai_usage_log");
        jdbc.update("DELETE FROM member WHERE email LIKE 'chat-%@example.com'");
    }

    @Test
    @DisplayName("도구 호출 → 실제 가격 서비스 → 최종 답. 모델이 다른 숫자를 말해도 evidence·links는 서버 값이다")
    void latestPriceFlow() throws Exception {
        traded("3211", 101, "2026-12-07", "2345.5000");
        GMS.enqueue(FakeGmsServer.toolCall("c1", "get_latest_price", "{\"item\":\"양파\",\"region\":\"춘천\"}", 10, 5));
        GMS.enqueue(FakeGmsServer.text("춘천 양파는 9,999원이에요. /prices?region=0000", 20, 8));

        api.ask(token, "춘천 양파 소매가 알려줘")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.answer").value("춘천 양파는 9,999원이에요. /prices?region=0000"))
                .andExpect(jsonPath("$.evidence", hasSize(1)))
                .andExpect(jsonPath("$.evidence[0].itemId").value(101))
                .andExpect(jsonPath("$.evidence[0].itemName").value("양파"))
                .andExpect(jsonPath("$.evidence[0].regionCode").value("3211"))
                .andExpect(jsonPath("$.evidence[0].regionName").value("춘천"))
                .andExpect(jsonPath("$.evidence[0].basis").value("최신 관측"))
                .andExpect(jsonPath("$.evidence[0].observedAt").value("2026-12-07"))
                .andExpect(jsonPath("$.evidence[0].priceType").value("RETAIL"))
                .andExpect(jsonPath("$.evidence[0].source").value("SYNTHETIC"))
                .andExpect(jsonPath("$.evidence[0].priceTypeLabel").value("시험용 합성 자료(실제 가격 아님)"))
                .andExpect(jsonPath("$.evidence[0].price").value(2346))
                .andExpect(jsonPath("$.evidence[0].unit").value("1kg"))
                .andExpect(jsonPath("$.evidence[0].basePrice").value(nullValue()))
                .andExpect(jsonPath("$.evidence[0].baseObservedAt").value(nullValue()))
                .andExpect(jsonPath("$.evidence[0].change").value(nullValue()))
                .andExpect(jsonPath("$.links", hasSize(1)))
                .andExpect(jsonPath("$.links[0].label").value("춘천 양파 가격 차트 보기"))
                .andExpect(jsonPath("$.links[0].route").value("/prices?region=3211&item=101"));

        assertThat(GMS.requests()).hasSize(2);
        JsonNode first = GMS.requests().getFirst().json();
        assertThat(first.path("tools").size()).isEqualTo(3);
        assertThat(first.path("messages").get(0).path("role").stringValue()).isEqualTo("developer");
        assertThat(first.path("messages").get(0).path("content").stringValue()).contains("시세");
        JsonNode toolResult = toolResult(1, 0);
        assertThat(toolResult.path("price").longValue()).isEqualTo(2346);
        assertThat(toolResult.path("item").path("unit").stringValue()).isEqualTo("1kg");
        assertThat(toolResult.path("priceTypeLabel").stringValue()).contains("합성");
        assertThat(jdbc.queryForMap("SELECT prompt_version, tools, status FROM ai_usage_log"))
                .containsEntry("prompt_version", "price-chat.v3")
                .containsEntry("tools", "get_latest_price")
                .containsEntry("status", "SUCCESS");
    }

    @Test
    @DisplayName("변화 + 지역 비교: 근거는 비교한 14곳까지, 링크는 지역을 지정한 도구의 지역만(중복 제거)")
    void changeAndCompareFlow() throws Exception {
        traded("3211", 101, "2026-11-30", "2000");
        traded("3211", 101, "2026-12-07", "2300");
        traded("3214", 101, "2026-12-07", "2500");
        GMS.enqueue(FakeGmsServer.toolCall("c1", "get_price_change", "{\"item\":\"101\",\"region\":\"3211\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.toolCall("c2", "compare_regions", "{\"item\":\"양파\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.toolCall("c3", "get_latest_price", "{\"item\":\"양파\",\"region\":\"춘천\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("올랐어요.", 1, 1));

        api.ask(token, "춘천 양파값 지난주보다 올랐어? 다른 지역보다 비싸?")
                .andExpect(status().isOk())
                // 변화 1 + 비교 14 + 최신 1
                .andExpect(jsonPath("$.evidence", hasSize(16)))
                .andExpect(jsonPath("$.evidence[0].price").value(2300))
                .andExpect(jsonPath("$.evidence[0].basePrice").value(2000))
                .andExpect(jsonPath("$.evidence[0].baseObservedAt").value("2026-11-30"))
                .andExpect(jsonPath("$.evidence[0].change").value(300))
                .andExpect(jsonPath("$.evidence[1].regionName").value("강릉"))
                .andExpect(jsonPath("$.evidence[3].price").value(nullValue()))
                .andExpect(jsonPath("$.evidence[3].observedAt").value(nullValue()))
                .andExpect(jsonPath("$.links[*].route", contains("/prices?region=3211&item=101")));

        JsonNode compare = toolResult(3, 1);
        assertThat(compare.path("averagePrice").longValue()).isEqualTo(2400);
        assertThat(compare.path("regions").size()).isEqualTo(14);
    }

    @Test
    @DisplayName("지역 비교만 한 답의 링크는 최고가·최저가 지역 두 곳이다")
    void compareOnlyLinks() throws Exception {
        traded("3211", 102, "2026-12-07", "28000");
        traded("3214", 102, "2026-12-07", "31000");
        traded("3311", 102, "2026-12-07", "30000");
        GMS.enqueue(FakeGmsServer.toolCall("c1", "compare_regions", "{\"item\":\"사과\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("강릉이 가장 비싸요.", 1, 1));

        api.ask(token, "사과 어디가 비싸?")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence", hasSize(14)))
                .andExpect(jsonPath("$.evidence[0].unit").value("10개"))
                .andExpect(jsonPath("$.links[*].label", contains("강릉 사과 가격 차트 보기", "춘천 사과 가격 차트 보기")))
                .andExpect(jsonPath(
                        "$.links[*].route", contains("/prices?region=3214&item=102", "/prices?region=3211&item=102")));
    }

    @Test
    @DisplayName("미지원 품목·지역은 지원 목록을 모델에 돌려주고 근거·링크가 없다")
    void unsupported() throws Exception {
        GMS.enqueue(FakeGmsServer.toolCall("c1", "get_latest_price", "{\"item\":\"배추\",\"region\":\"춘천\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.toolCall("c2", "get_latest_price", "{\"item\":\"양파\",\"region\":\"서울\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("아직 시세를 제공하지 않아요.", 1, 1));

        api.ask(token, "서울 배추값 알려줘")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence", hasSize(0)))
                .andExpect(jsonPath("$.links", hasSize(0)));

        assertThat(toolResult(1, 0).path("error").stringValue()).isEqualTo("UNSUPPORTED_ITEM");
        assertThat(toolResult(1, 0).path("supportedItems").size()).isEqualTo(12);
        assertThat(toolResult(2, 1).path("error").stringValue()).isEqualTo("UNSUPPORTED_REGION");
        assertThat(toolResult(2, 1).path("supportedRegions").size()).isEqualTo(14);
    }

    @Test
    @DisplayName("관측이 없는 조합은 값 없는 근거로 알리고, 도구를 쓰지 않은 답은 근거가 없다")
    void noObservationAndNoTool() throws Exception {
        GMS.enqueue(FakeGmsServer.toolCall("c1", "get_latest_price", "{\"item\":\"양파\",\"region\":\"제주\"}", 1, 1));
        GMS.enqueue(FakeGmsServer.text("아직 관측이 없어요.", 1, 1));
        api.ask(token, "제주 양파값")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence[0].basis").value("관측 없음"))
                .andExpect(jsonPath("$.evidence[0].price").value(nullValue()))
                .andExpect(jsonPath("$.evidence[0].observedAt").value(nullValue()));
        assertThat(toolResult(1, 0).path("status").stringValue()).isEqualTo("NO_OBSERVATION");

        GMS.enqueue(FakeGmsServer.text("저는 농산물 시세를 알려 드려요.", 1, 1));
        api.send(token, """
                        {"messages":[{"role":"user","content":"안녕"},{"role":"assistant","content":"2,000원이에요"},
                                     {"role":"user","content":"날씨 어때?"}]}
                        """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence", hasSize(0)))
                .andExpect(jsonPath("$.links", hasSize(0)));
    }

    @Test
    @DisplayName("비회원은 401, 검증 실패는 400이며 GMS를 부르지 않고 횟수를 쓰지 않는다")
    void authAndValidation() throws Exception {
        api.ask(null, "q")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/ai/usage")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/ai/chat")).andExpect(status().is4xxClientError());

        for (String body : List.of(
                "{}",
                "{\"messages\":[]}",
                "{\"messages\":[{\"role\":\"system\",\"content\":\"x\"},{\"role\":\"user\",\"content\":\"q\"}]}",
                "{\"messages\":[{\"role\":\"developer\",\"content\":\"x\"}]}",
                "{\"messages\":[{\"role\":\"tool\",\"content\":\"x\"}]}",
                "{\"messages\":[{\"role\":\"user\",\"content\":\"q\"},{\"role\":\"assistant\",\"content\":\"a\"}]}",
                "{\"messages\":[{\"role\":\"user\",\"content\":\"" + "가".repeat(501) + "\"}]}",
                "{\"messages\":[" + "{\"role\":\"user\",\"content\":\"q\"},".repeat(20)
                        + "{\"role\":\"user\",\"content\":\"q\"}]}",
                "{\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\"}]}]}",
                "not-json")) {
            api.send(token, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }

        assertThat(GMS.requests()).isEmpty();
        api.usage(token)
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(3));
    }

    @Test
    @DisplayName("504는 AI_TIMEOUT·429는 AI_UNAVAILABLE이며 횟수를 돌려준다. 한도를 넘으면 429, AI-3은 본인의 남은 횟수")
    void quotaUsageAndProviderFailures() throws Exception {
        api.usage(token)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.profiles['price-chat'].available").value(true))
                .andExpect(jsonPath("$.profiles['price-chat'].dailyLimit").value(3))
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(3))
                .andExpect(jsonPath("$.profiles['crop-coaching'].available").value(false))
                .andExpect(jsonPath("$.profiles['crop-coaching'].dailyLimit").value(10))
                .andExpect(jsonPath("$.profiles['crop-coaching'].remaining").value(10));

        GMS.enqueue(FakeGmsServer.Reply.of(504, ""));
        api.ask(token, "q")
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("AI_TIMEOUT"));
        GMS.enqueue(FakeGmsServer.Reply.of(429, ""));
        api.ask(token, "q")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));
        api.usage(token)
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(3));

        for (int i = 0; i < 3; i++) {
            api.ask(token, "q").andExpect(status().isOk());
        }
        api.ask(token, "q")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AI_QUOTA_EXCEEDED"));
        api.usage(token)
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(0));
        api.usage(api.newMemberToken())
                .andExpect(jsonPath("$.profiles['price-chat'].remaining").value(3));
    }

    @Test
    @DisplayName("지역 비교 도중에 적재가 커밋돼도 한 읽기 트랜잭션의 한 시점만 본다")
    void compareReadsOneSnapshot() {
        List<Boolean> readOnly = commitDuringRead(() -> {
            for (String region :
                    jdbc.queryForList("SELECT source_region_code FROM price_region WHERE active", String.class)) {
                traded(region, 101, "2026-12-07", "2000");
            }
        });

        JsonNode result = run("compare_regions", "{\"item\":\"양파\"}");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM price_daily_actual", Integer.class))
                .isEqualTo(14);
        assertThat(result.path("regions").size()).isEqualTo(14);
        assertThat(result.path("pricedRegionCount").intValue()).isZero();
        assertThat(readOnly).hasSize(14).containsOnly(true);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                .isFalse();
    }

    @Test
    @DisplayName("가격 변화의 최신 관측과 비교 대상은 같은 시점에서 읽는다")
    void changeReadsOneSnapshot() {
        traded("3211", 101, "2026-12-07", "2300");
        commitDuringRead(() -> traded("3211", 101, "2026-11-30", "2000"));

        JsonNode result = run("get_price_change", "{\"item\":\"양파\",\"region\":\"춘천\"}");

        assertThat(result.path("price").longValue()).isEqualTo(2300);
        assertThat(result.path("basePrice").isNull()).isTrue();
    }

    /** 첫 조합 확인(트랜잭션의 첫 조회 뒤) 때 다른 연결로 {@code write}를 커밋한다. 돌려주는 목록은 조합 확인마다의 "읽기 전용 트랜잭션 안인가"다. */
    private List<Boolean> commitDuringRead(Runnable write) {
        List<Boolean> readOnly = new ArrayList<>();
        AtomicBoolean written = new AtomicBoolean();
        doAnswer(call -> {
                    readOnly.add(TransactionSynchronizationManager.isActualTransactionActive()
                            && TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                    if (written.compareAndSet(false, true)) {
                        // 다른 스레드라 도구의 트랜잭션에 참여하지 않는다.
                        CompletableFuture.runAsync(write).join();
                    }
                    return call.callRealMethod();
                })
                .when(availability)
                .isAvailable(any(), any());
        return readOnly;
    }

    private JsonNode run(String name, String arguments) {
        PriceTool tool =
                tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        return JSON.readTree(
                tool.execute(new AiToolContext(1L, OffsetDateTime.parse("2026-12-08T12:00+09:00")), arguments));
    }

    /** {@code request}번째(0부터) GMS 요청에 실린 {@code index}번째 도구 결과. */
    private JsonNode toolResult(int request, int index) {
        List<String> results = new ArrayList<>();
        for (JsonNode message : GMS.requests().get(request).json().path("messages")) {
            if (message.path("role").stringValue().equals("tool")) {
                results.add(message.path("content").stringValue());
            }
        }
        return JSON.readTree(results.get(index));
    }

    private void traded(String region, long item, String date, String price) {
        assertThat(jdbc.update(
                        "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price,"
                                + " valid_market_count, missing_market_count, calc_rule_version, created_at, updated_at)"
                                + " SELECT id, ?, ?, 'TRADED', ?, 1, 0, 'SYNTHETIC_TEST_V0', NOW(6), NOW(6)"
                                + " FROM price_region WHERE source_region_code = ?",
                        item,
                        LocalDate.parse(date),
                        new BigDecimal(price),
                        region))
                .isEqualTo(1);
    }
}
