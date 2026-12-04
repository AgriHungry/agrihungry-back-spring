package com.agrihungry.price.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.dto.PriceResponses.ItemRef;
import com.agrihungry.price.dto.PriceResponses.Prediction;
import com.agrihungry.price.dto.PriceResponses.PredictionSeries;
import com.agrihungry.price.service.PriceQueryService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** I-4의 HTTP 계약(경로·검증·JSON 모양)과 등록 조건. 서비스는 대역이며 Docker 없이 돈다. */
class PricePredictionControllerWebMvcTest {

    private static final String ON = PriceReadApiGate.ENABLED_PROPERTY + "=true";
    private static final String INTERVAL = PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY";

    private static MockHttpServletRequestBuilder request() {
        return get("/api/v1/price-predictions").param("itemId", "1").param("region", "3211");
    }

    @Nested
    @DisplayName("조회 API와 간격 라벨이 모두 있음")
    @WebMvcTest(
            controllers = {
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            },
            properties = {
                PriceReadApiGate.ENABLED_PROPERTY + "=true",
                PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY"
            })
    @AutoConfigureMockMvc(addFilters = false)
    class Enabled {

        @Autowired
        MockMvc mockMvc;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("계약의 200 예시 모양: 날짜·KST 오프셋 시각·정수 가격·null 구간 키")
        void shape() throws Exception {
            when(service.predictions("3211", 1, null, null))
                    .thenReturn(new PredictionSeries(
                            new ItemRef(1, "배추"),
                            "3211",
                            "1포기",
                            "SYNTHETIC",
                            "RETAIL",
                            "KRW",
                            true,
                            LocalDate.of(2026, 11, 20),
                            OffsetDateTime.parse("2026-11-20T09:30:00+09:00"),
                            "v1",
                            "DAY",
                            List.of(new Prediction(LocalDate.of(2026, 11, 21), 3900L, null, null))));

            mockMvc.perform(request())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.item.itemId").value(1))
                    .andExpect(jsonPath("$.region").value("3211"))
                    .andExpect(jsonPath("$.available").value(true))
                    .andExpect(jsonPath("$.baseDate").value("2026-11-20"))
                    .andExpect(jsonPath("$.generatedAt").value("2026-11-20T09:30:00+09:00"))
                    .andExpect(jsonPath("$.modelVersion").value("v1"))
                    .andExpect(jsonPath("$.interval").value("DAY"))
                    .andExpect(jsonPath("$.predictions[0].date").value("2026-11-21"))
                    .andExpect(jsonPath("$.predictions[0].price").value(3900))
                    .andExpect(jsonPath("$.predictions[0]", hasKey("lowerBound")))
                    .andExpect(jsonPath("$.predictions[0].lowerBound").value(nullValue()))
                    .andExpect(jsonPath("$.predictions[0]", hasKey("upperBound")));
        }

        @Test
        @DisplayName("배치가 없는 응답은 null 키를 생략하지 않는다")
        void emptyShape() throws Exception {
            when(service.predictions("3211", 1, null, null))
                    .thenReturn(new PredictionSeries(
                            new ItemRef(1, "배추"),
                            "3211",
                            "1포기",
                            "SYNTHETIC",
                            "RETAIL",
                            "KRW",
                            false,
                            null,
                            null,
                            null,
                            null,
                            List.of()));

            mockMvc.perform(request())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.available").value(false))
                    .andExpect(jsonPath("$", hasKey("baseDate")))
                    .andExpect(jsonPath("$", hasKey("generatedAt")))
                    .andExpect(jsonPath("$", hasKey("modelVersion")))
                    .andExpect(jsonPath("$", hasKey("interval")))
                    .andExpect(jsonPath("$.interval").value(nullValue()))
                    .andExpect(jsonPath("$.predictions", hasSize(0)));
        }

        @Test
        @DisplayName("from만 지정하면 400 INVALID_INPUT, 서비스를 부르지 않는다")
        void halfRange() throws Exception {
            mockMvc.perform(request().param("from", "2026-11-21"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                    .andExpect(jsonPath("$.errors[0].field").value("to"));
            verifyNoInteractions(service);
        }
    }

    private static void assertPredictionUnavailable(
            MockMvc mockMvc, PriceQueryService service, ApplicationContext context, Class<?> handler) throws Exception {
        assertThat(context.getBeanNamesForType(PricePredictionController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(handler)).hasSize(1);
        PriceReadApiDisabledWebMvcTest.assertUnavailable(mockMvc, PriceReadApiDisabledWebMvcTest.predictionRequests());
        verifyNoInteractions(service);
    }

    @Nested
    @DisplayName("스위치 없음(기본): 간격 라벨이 있어도 503")
    @WebMvcTest(
            controllers = {
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            },
            properties = PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=TEST_DAY")
    @AutoConfigureMockMvc(addFilters = false)
    class SwitchOff {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        ApplicationContext context;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("정상·누락·형식 오류 파라미터 모두 503 PRICE_API_UNAVAILABLE, 서비스를 부르지 않는다")
        void unavailable() throws Exception {
            assertPredictionUnavailable(mockMvc, service, context, PriceReadApiDisabledController.class);
        }
    }

    @Nested
    @DisplayName("조회 API는 켰지만 간격 라벨이 없음")
    @WebMvcTest(
            controllers = {
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            },
            properties = PriceReadApiGate.ENABLED_PROPERTY + "=true")
    @AutoConfigureMockMvc(addFilters = false)
    class NoInterval {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        ApplicationContext context;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("정상·누락·형식 오류 파라미터 모두 503 PRICE_API_UNAVAILABLE, 서비스를 부르지 않는다")
        void unavailable() throws Exception {
            assertPredictionUnavailable(mockMvc, service, context, PricePredictionDisabledController.class);
        }
    }

    @Nested
    @DisplayName("조회 API는 켰지만 간격 라벨이 false")
    @WebMvcTest(
            controllers = {
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            },
            properties = {
                PriceReadApiGate.ENABLED_PROPERTY + "=true",
                PriceReadApiGate.PREDICTION_INTERVAL_PROPERTY + "=false"
            })
    @AutoConfigureMockMvc(addFilters = false)
    class FalseInterval {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        ApplicationContext context;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("정상·누락·형식 오류 파라미터 모두 503 PRICE_API_UNAVAILABLE, 서비스를 부르지 않는다")
        void unavailable() throws Exception {
            assertPredictionUnavailable(mockMvc, service, context, PricePredictionDisabledController.class);
        }
    }
}
