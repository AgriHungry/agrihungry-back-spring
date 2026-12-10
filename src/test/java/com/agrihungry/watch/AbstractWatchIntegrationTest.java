package com.agrihungry.watch;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.auth.support.MutableClock;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 출하 관찰 통합 테스트의 공통 준비. 서비스 날짜는 {@link MutableClock}으로 2026-12-10 12:00 KST에 고정한다. 카탈로그·실측·예측은 모두 <b>합성 값</b>이며 테스트가 넣고
 * 비운다(시드 카탈로그 행도 지우고 다시 넣는다). 회원 둘(alice, bob)은 실제 로그인으로 access token을 받는다.
 */
abstract class AbstractWatchIntegrationTest {

    static final String PASSWORD = "correct-horse-1";
    static final Instant NOW = Instant.parse("2026-12-10T03:00:00Z"); // 2026-12-10 12:00 KST
    static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime BASE = LocalDateTime.of(2026, 12, 1, 9, 0);
    static final String API = "/api/v1/watch-groups";

    /** 합성 카탈로그: 지역 31(3211, 활성)·32(9102, 활성)·33(9103, 비활성), 품목 1(배추)·2(무, 비활성)·3(양파)·4(파, 미제공). */
    static final long REGION = 31;

    static final long OTHER_REGION = 32;
    static final long INACTIVE_REGION = 33;
    static final long CABBAGE = 1;
    static final long INACTIVE_ITEM = 2;
    static final long ONION = 3;
    static final long UNOFFERED = 4;

    private static final List<String> TABLES = List.of(
            "watch_item",
            "watch_group",
            "price_prediction_result",
            "price_prediction_batch",
            "price_daily_actual_market",
            "price_daily_actual",
            "price_source_market",
            "price_item",
            "price_region",
            "member_signup_consent",
            "social_account",
            "member");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    MutableClock clock;

    long alice;
    long bob;
    String aliceToken;
    String bobToken;

    @BeforeEach
    void setUpWatch() throws Exception {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        clock.setTo(NOW);
        catalog();
        alice = member("alice@example.com", "alice1");
        bob = member("bob@example.com", "bob222");
        aliceToken = login("alice@example.com");
        bobToken = login("bob@example.com");
    }

    @AfterEach
    void clean() {
        TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
        clock.reset();
    }

    // ------------------------------------------------------------------ 요청

    ResultActions call(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return mockMvc.perform(request);
    }

    ResultActions json(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        return call(request.contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    ResultActions createGroup(String token, String body) throws Exception {
        return json(post(API), token, body);
    }

    ResultActions listGroups(String token) throws Exception {
        return call(get(API), token);
    }

    ResultActions detail(String token, long groupId) throws Exception {
        return call(get(API + "/" + groupId), token);
    }

    ResultActions rename(String token, long groupId, String body) throws Exception {
        return json(patch(API + "/" + groupId), token, body);
    }

    ResultActions deleteGroup(String token, long groupId) throws Exception {
        return call(delete(API + "/" + groupId), token);
    }

    ResultActions addItem(String token, long groupId, String body) throws Exception {
        return json(post(API + "/" + groupId + "/items"), token, body);
    }

    ResultActions patchItem(String token, long groupId, long itemId, String body) throws Exception {
        return json(patch(API + "/" + groupId + "/items/" + itemId), token, body);
    }

    ResultActions removeItem(String token, long groupId, long itemId) throws Exception {
        return call(delete(API + "/" + groupId + "/items/" + itemId), token);
    }

    /** 빈 그룹을 만들고 ID를 돌려준다. */
    long group(String token, String name) throws Exception {
        String body = createGroup(token, "{\"name\":\"" + name + "\"}")
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return ((Number) JsonPath.read(body, "$.groupId")).longValue();
    }

    static String itemJson(String regionCode, long itemId, LocalDate shipDate, String label) {
        return "{\"regionCode\":\"" + regionCode + "\",\"itemId\":" + itemId + ",\"shipDate\":\"" + shipDate + "\""
                + (label == null ? "" : ",\"label\":\"" + label + "\"") + "}";
    }

    static long id(ResultActions actions, String path) throws Exception {
        return ((Number) JsonPath.read(actions.andReturn().getResponse().getContentAsString(), path)).longValue();
    }

    static void expectError(ResultActions actions, int status, String code) throws Exception {
        actions.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    // ------------------------------------------------------------------ 데이터

    void catalog() {
        region(REGION, "3211", "춘천", true);
        region(OTHER_REGION, "9102", "합성지역", true);
        region(INACTIVE_REGION, "9103", "닫힌지역", false);
        item(CABBAGE, "211", "1포기", "배추", true);
        item(INACTIVE_ITEM, "231", "1개", "무", false);
        item(ONION, "245", "1kg", "양파", true);
        item(UNOFFERED, "246", "1kg", "파", true);
    }

    void region(long id, String code, String name, boolean active) {
        jdbc.update(
                "INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                id,
                code,
                name,
                active,
                BASE,
                BASE);
    }

    void item(long id, String productCode, String unit, String name, boolean active) {
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name,"
                        + " variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '200', ?, '01', '04', ?, ?, '가을', '상품', ?, ?, ?)",
                id,
                productCode,
                unit,
                name,
                active,
                BASE,
                BASE);
    }

    void traded(long region, long item, LocalDate date, String price) {
        actual(region, item, date, "TRADED", price);
    }

    void missing(long region, long item, LocalDate date) {
        actual(region, item, date, "MISSING", null);
    }

    void actual(long region, long item, LocalDate date, String status, String price) {
        boolean traded = "TRADED".equals(status);
        jdbc.update(
                "INSERT INTO price_daily_actual (region_id, item_id, price_date, status, price, valid_market_count,"
                        + " missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, 'SYNTHETIC_TEST_V0', NULL, ?, ?)",
                region,
                item,
                date,
                status,
                price == null ? null : new BigDecimal(price),
                traded ? 1 : 0,
                traded ? 0 : 1,
                BASE,
                BASE);
    }

    long member(String email, String nickname) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("withdrawn_at", null);
        row.put("created_at", BASE);
        row.put("updated_at", BASE);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingGeneratedKeyColumns("id")
                .usingColumns(row.keySet().toArray(String[]::new))
                .executeAndReturnKey(row)
                .longValue();
    }

    String login(String email) throws Exception {
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }
}
