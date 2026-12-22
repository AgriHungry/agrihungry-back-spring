package com.agrihungry.price.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.service.PriceQueryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 기본(스위치 없음)과 명시적 {@code false}에서 I-0~I-4가 실제 조회 없이 503 {@code PRICE_API_UNAVAILABLE}만 내는지 본다. 실제·꺼짐 컨트롤러를 모두 후보로 주고
 * 조건이 꺼짐 쪽만 고르는지 확인한다. 서비스 대역은 "실제 컨트롤러가 잘못 등록돼도 호출되지 않았는지" 확인하는 용도다. Docker 없이 돈다.
 */
class PriceReadApiDisabledWebMvcTest {

    /** 모든 경로: 정상 파라미터, 누락, 형식 오류 모두 같은 503이어야 한다(검증 결과·404·임시 조합 규칙이 새지 않음). */
    static MockHttpServletRequestBuilder[] requests() {
        return new MockHttpServletRequestBuilder[] {
            get("/api/v1/price-regions"),
            get("/api/v1/items"),
            get("/api/v1/items").param("region", "9001"),
            get("/api/v1/prices/latest").param("region", "9001"),
            get("/api/v1/prices/latest"),
            get("/api/v1/prices")
                    .param("itemId", "1")
                    .param("region", "9001")
                    .param("from", "2026-11-01")
                    .param("to", "2026-11-20"),
            get("/api/v1/prices").param("itemId", "abc"),
        };
    }

    /** I-4: 정상 파라미터, 누락, 형식 오류. */
    static MockHttpServletRequestBuilder[] predictionRequests() {
        return new MockHttpServletRequestBuilder[] {
            get("/api/v1/price-predictions").param("itemId", "1").param("region", "9001"),
            get("/api/v1/price-predictions")
                    .param("itemId", "1")
                    .param("region", "9001")
                    .param("from", "2026-11-01")
                    .param("to", "2026-11-20"),
            get("/api/v1/price-predictions"),
            get("/api/v1/price-predictions")
                    .param("itemId", "1")
                    .param("region", "9001")
                    .param("from", "2026-11-01"),
            get("/api/v1/price-predictions").param("itemId", "abc").param("from", "2026/11/01"),
        };
    }

    static void assertAllUnavailable(MockMvc mockMvc, PriceQueryService service, ApplicationContext context)
            throws Exception {
        assertThat(context.getBeanNamesForType(PriceController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(PricePredictionController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(PricePredictionDisabledController.class))
                .isEmpty();
        assertThat(context.getBeanNamesForType(PriceReadApiDisabledController.class))
                .hasSize(1);
        assertUnavailable(mockMvc, requests());
        assertUnavailable(mockMvc, predictionRequests());
        verifyNoInteractions(service);
    }

    static void assertUnavailable(MockMvc mockMvc, MockHttpServletRequestBuilder[] requests) throws Exception {
        for (MockHttpServletRequestBuilder request : requests) {
            mockMvc.perform(request)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("PRICE_API_UNAVAILABLE"))
                    .andExpect(jsonPath("$.status").value(503))
                    .andExpect(jsonPath("$.errors").doesNotExist());
        }
    }

    @Nested
    @DisplayName("스위치 없음(기본)")
    @WebMvcTest(
            controllers = {
                PriceController.class,
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            })
    @AutoConfigureMockMvc(addFilters = false)
    class Default {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        ApplicationContext context;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("I-0~I-4는 503 PRICE_API_UNAVAILABLE이고 서비스를 부르지 않는다")
        void unavailable() throws Exception {
            assertAllUnavailable(mockMvc, service, context);
        }
    }

    @Nested
    @DisplayName("명시적 false")
    @WebMvcTest(
            controllers = {
                PriceController.class,
                PricePredictionController.class,
                PriceReadApiDisabledController.class,
                PricePredictionDisabledController.class
            },
            properties = PriceReadApiGate.ENABLED_PROPERTY + "=false")
    @AutoConfigureMockMvc(addFilters = false)
    class ExplicitFalse {

        @Autowired
        MockMvc mockMvc;

        @Autowired
        ApplicationContext context;

        @MockitoBean
        PriceQueryService service;

        @Test
        @DisplayName("I-0~I-4는 503 PRICE_API_UNAVAILABLE이고 서비스를 부르지 않는다")
        void unavailable() throws Exception {
            assertAllUnavailable(mockMvc, service, context);
        }
    }
}
