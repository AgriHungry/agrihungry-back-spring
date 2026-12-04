package com.agrihungry.price;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.TestcontainersConfiguration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 스위치를 건드리지 않은 전체 앱(보안 체인·실제 MySQL)에서 I-0~I-4가 503 {@code PRICE_API_UNAVAILABLE}만 내고, 카탈로그에 합성 행이 있어도 어떤 지역·품목·가격도
 * 노출하지 않는지 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest
class PriceApiDefaultOffIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        clean();
        jdbc.update("INSERT INTO price_region (source_region_code, name, active, created_at, updated_at)"
                + " VALUES ('9001', '합성지역A', TRUE, NOW(6), NOW(6))");
    }

    @AfterEach
    void clean() {
        List.of(
                        "price_prediction_result",
                        "price_prediction_batch",
                        "price_daily_actual_market",
                        "price_daily_actual",
                        "price_source_market",
                        "price_item",
                        "price_region")
                .forEach(table -> jdbc.update("DELETE FROM " + table));
    }

    @Test
    @DisplayName("기본 꺼짐: 다섯 경로 모두 503 PRICE_API_UNAVAILABLE, 지역 행이 있어도 노출 없음")
    void defaultOff() throws Exception {
        for (var request : List.of(
                get("/api/v1/price-regions"),
                get("/api/v1/items").param("region", "9001"),
                get("/api/v1/items"),
                get("/api/v1/prices/latest").param("region", "9001"),
                get("/api/v1/prices")
                        .param("itemId", "1")
                        .param("region", "9001")
                        .param("from", "2026-11-01")
                        .param("to", "2026-11-02"),
                get("/api/v1/price-predictions").param("itemId", "1").param("region", "9001"),
                get("/api/v1/price-predictions"),
                get("/api/v1/price-predictions").param("itemId", "abc"),
                get("/api/v1/price-regions").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"),
                get("/api/v1/price-predictions").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))) {
            mockMvc.perform(request)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("PRICE_API_UNAVAILABLE"));
        }
    }
}
