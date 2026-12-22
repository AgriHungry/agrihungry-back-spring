package com.agrihungry.post;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.post.catalog.ItemCatalog;
import com.agrihungry.post.catalog.PriceItemCatalog;
import com.agrihungry.price.config.PriceReadApiGate;
import com.jayway.jsonpath.JsonPath;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * {@code app.community.item-source=price-catalog}에서 가격 I-1의 itemId로 게시글을 쓰고 읽는다(실제 MySQL·Redis). 지역·품목·허용 목록은 모두 <b>합성 값</b>이며
 * 운영 목록이 아니다. 허용 목록을 정적 설정으로 주려고 품목 id를 지정해 넣는다.
 *
 * <p>501 활성(지역 9001), 502 활성·501과 같은 이름(지역 9003), 503 활성이나 목록 밖, 504 목록에 있으나 비활성, 505 비활성 지역 9002의 목록에만 있음.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "app.community.item-source=price-catalog",
            PriceReadApiGate.ENABLED_PROPERTY + "=true",
            PriceReadApiGate.DATA_ORIGIN_PROPERTY + "=synthetic",
            "app.price.read-api.availability.regions.9001=501,504",
            "app.price.read-api.availability.regions.9002=505",
            "app.price.read-api.availability.regions.9003=502"
        })
class PostPriceCatalogIntegrationTest {

    private static final String POSTS = "/api/v1/posts";
    private static final String PASSWORD = "correct-horse-1";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ItemCatalog catalog;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        region("9001", true);
        region("9002", false);
        region("9003", true);
        item(501, "합성품목가", "1개", true);
        item(502, "합성품목가", "10개", true);
        item(503, "합성품목나", "1개", true);
        item(504, "합성품목다", "1개", false);
        item(505, "합성품목라", "1개", true);
        member();
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"price-item@example.test\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        token = JsonPath.read(body, "$.accessToken");
    }

    @AfterEach
    void clean() {
        for (String table :
                List.of("notification", "post_daily_view", "post", "member", "price_item", "price_region")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("I-1이 준 모든 itemId로 게시글 작성 201, 품목별 목록·상세에 price_item 이름이 붙는다")
    void itemsFromPriceApiCanTagPosts() throws Exception {
        assertThat(catalog).isInstanceOf(PriceItemCatalog.class);
        String items = mockMvc.perform(get("/api/v1/items"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Integer> ids = JsonPath.read(items, "$[*].itemId");
        assertThat(ids).containsExactly(501, 502);

        for (int id : ids) {
            long postId = createdId(create(id)
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.item.itemId").value(id))
                    .andExpect(jsonPath("$.item.name").value("합성품목가")));
            mockMvc.perform(get(POSTS).param("itemId", String.valueOf(id)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content[*].postId", contains((int) postId)))
                    .andExpect(jsonPath("$.content[0].item.itemId").value(id))
                    .andExpect(jsonPath("$.content[0].item.name").value("합성품목가"));
            mockMvc.perform(get(POSTS + "/" + postId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.item.name").value("합성품목가"));
        }
        mockMvc.perform(get(POSTS))
                .andExpect(jsonPath("$.content[*].item.itemId", contains(502, 501)))
                .andExpect(jsonPath("$.content[*].item.name", contains("합성품목가", "합성품목가")));
    }

    @Test
    @DisplayName("없는 itemId·목록 밖·비활성·비활성 지역에만 있는 품목은 작성·수정 모두 404 ITEM_NOT_FOUND")
    void itemsOutsideThePriceSetAreRejected() throws Exception {
        long postId = createdId(create(501).andExpect(status().isCreated()));
        for (int id : List.of(999, 503, 504, 505)) {
            create(id)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
            change(postId, "{\"itemId\":" + id + "}")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post", Long.class)).isEqualTo(1);
        change(postId, "{\"itemId\":502}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.itemId").value(502));
    }

    @Test
    @DisplayName("저장된 품목이 집합에서 빠지면 item은 null이고 저장 값·품목별 목록은 유지된다")
    void storedItemThatLeftTheSet() throws Exception {
        long kept = createdId(create(502).andExpect(status().isCreated()));
        long gone = createdId(create(501).andExpect(status().isCreated()));
        jdbc.update("UPDATE price_item SET active = FALSE WHERE id = 501");

        mockMvc.perform(get(POSTS))
                .andExpect(jsonPath("$.content[*].postId", contains((int) gone, (int) kept)))
                .andExpect(jsonPath("$.content[0].item").value(nullValue()))
                .andExpect(jsonPath("$.content[1].item.itemId").value(502));
        mockMvc.perform(get(POSTS).param("itemId", "501"))
                .andExpect(jsonPath("$.content[*].postId", contains((int) gone)))
                .andExpect(jsonPath("$.content[0].item").value(nullValue()));
        mockMvc.perform(get(POSTS + "/" + gone)).andExpect(jsonPath("$.item").value(nullValue()));
        change(gone, "{\"title\":\"제목만 수정\"}").andExpect(status().isOk());
        change(gone, "{\"itemId\":501}").andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, gone))
                .isEqualTo(501);
    }

    private ResultActions create(int itemId) throws Exception {
        return send(
                post(POSTS), "{\"category\":\"FREE\",\"title\":\"제목\",\"content\":\"내용\",\"itemId\":" + itemId + "}");
    }

    private ResultActions change(long postId, String body) throws Exception {
        return send(patch(POSTS + "/" + postId), body);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static long createdId(ResultActions result) throws Exception {
        Number id = JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.postId");
        return id.longValue();
    }

    private void region(String code, boolean active) {
        jdbc.update(
                "INSERT INTO price_region (source_region_code, name, active, created_at, updated_at)"
                        + " VALUES (?, '합성지역', ?, ?, ?)",
                code,
                active,
                NOW,
                NOW);
    }

    private void item(long id, String name, String unit, boolean active) {
        jdbc.update(
                "INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit,"
                        + " product_name, variety_name, grade_name, active, created_at, updated_at)"
                        + " VALUES (?, '900', ?, '01', '04', ?, ?, '합성품종', '합성등급', ?, ?, ?)",
                id,
                String.valueOf(id),
                unit,
                name,
                active,
                NOW,
                NOW);
    }

    private void member() {
        Map<String, Object> row = new HashMap<>();
        row.put("email", "price-item@example.test");
        row.put("password_hash", passwordEncoder.encode(PASSWORD));
        row.put("nickname", "price01");
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("created_at", NOW);
        row.put("updated_at", NOW);
        new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row);
    }
}
