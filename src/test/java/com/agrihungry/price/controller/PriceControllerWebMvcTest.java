package com.agrihungry.price.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDisplay.Comparison;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.ItemRef;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.service.PriceQueryService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 가격 API의 HTTP 계약(경로·파라미터 검증·ProblemDetail·JSON 모양)만 본다. 서비스는 대역이다. Docker 없이 돈다. 인증 필터 동작은 PriceApiIntegrationTest가 본다.
 *
 * <p>API는 기본 꺼짐이라 이 테스트는 개발·테스트 전용 스위치를 <b>명시적으로 켠다</b>. 꺼진 기본 동작은 PriceReadApiDisabledWebMvcTest가 본다.
 */
@WebMvcTest(
        controllers = {PriceController.class, PriceReadApiDisabledController.class},
        properties = PriceReadApiGate.ENABLED_PROPERTY + "=true")
@AutoConfigureMockMvc(addFilters = false)
class PriceControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PriceQueryService service;

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("명시적으로 켜면 실제 컨트롤러만 등록되고 꺼짐 응답 컨트롤러는 없다")
    void enabled_onlyRealController() {
        assertThat(context.getBeanNamesForType(PriceController.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(PriceReadApiDisabledController.class))
                .isEmpty();
    }

    @Test
    @DisplayName("I-0: regionCode는 문자열로 직렬화된다")
    void regions_codeIsString() throws Exception {
        when(service.regions()).thenReturn(List.of(new PriceRegion("3211", "춘천")));
        mockMvc.perform(get("/api/v1/price-regions"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$[0].regionCode").value("3211"))
                .andExpect(jsonPath("$[0].regionCode").isString())
                .andExpect(jsonPath("$[0].name").value("춘천"));
    }

    @Test
    @DisplayName("I-1: region 생략은 합집합 조회(null 전달), 공백만 있는 region은 400")
    void items_regionOmitted_union() throws Exception {
        when(service.items(null)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/items")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        verify(service).items(null);
        mockMvc.perform(get("/api/v1/items").param("region", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("region"));
    }

    @Test
    @DisplayName("I-2: region 누락·공백은 400, field=region")
    void latest_regionMissing() throws Exception {
        mockMvc.perform(get("/api/v1/prices/latest"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("region"));
        mockMvc.perform(get("/api/v1/prices/latest").param("region", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("region"));
    }

    @Test
    @DisplayName("I-3: 누락 파라미터마다 errors 항목이 있다")
    void series_missingAll() throws Exception {
        mockMvc.perform(get("/api/v1/prices"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.instance").value("/api/v1/prices"))
                .andExpect(jsonPath("$.errors", hasSize(4)));
    }

    @Test
    @DisplayName("404 도메인 코드는 ProblemDetail code로 내려간다")
    void notFoundCodes() throws Exception {
        when(service.items("9999")).thenThrow(new BusinessException(ErrorCode.REGION_NOT_FOUND));
        mockMvc.perform(get("/api/v1/items").param("region", "9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REGION_NOT_FOUND"));

        when(service.series(anyString(), anyLong(), any(), any()))
                .thenThrow(new BusinessException(ErrorCode.ITEM_NOT_AVAILABLE_IN_REGION));
        mockMvc.perform(get("/api/v1/prices")
                        .param("itemId", "1")
                        .param("region", "9001")
                        .param("from", "2026-11-01")
                        .param("to", "2026-11-02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_AVAILABLE_IN_REGION"));
    }

    @Test
    @DisplayName("I-3 JSON: 정수 가격, nullable 필드는 생략하지 않고 null, 날짜는 YYYY-MM-DD")
    void series_jsonShape() throws Exception {
        LocalDate d20 = LocalDate.of(2026, 11, 20);
        PriceSeries body = new PriceSeries(
                new ItemRef(1, "배추"),
                "9001",
                "1포기",
                "KAMIS",
                "RETAIL",
                "KRW",
                null,
                Latest.of(
                        d20,
                        3800L,
                        PriceStatus.TRADED,
                        new Comparison(LocalDate.of(2026, 11, 19), 100L, new BigDecimal("2.7"))),
                List.of(
                        new DailyPrice(d20, 3800L, PriceStatus.TRADED),
                        new DailyPrice(LocalDate.of(2026, 11, 18), null, PriceStatus.MISSING)));
        when(service.series("9001", 1L, LocalDate.of(2026, 11, 1), d20)).thenReturn(body);

        mockMvc.perform(get("/api/v1/prices")
                        .param("itemId", "1")
                        .param("region", "9001")
                        .param("from", "2026-11-01")
                        .param("to", "2026-11-20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item.itemId").value(1))
                .andExpect(jsonPath("$.region").value("9001"))
                .andExpect(jsonPath("$.collectedAt").value(nullValue()))
                .andExpect(jsonPath("$", hasKey("collectedAt")))
                .andExpect(jsonPath("$.latest.date").value("2026-11-20"))
                .andExpect(jsonPath("$.latest.price").value(3800))
                .andExpect(jsonPath("$.latest.changeRate").value(2.7))
                .andExpect(jsonPath("$.prices[1]", hasKey("price")))
                .andExpect(jsonPath("$.prices[1].price").value(nullValue()))
                .andExpect(jsonPath("$.prices[1].status").value("MISSING"));
    }
}
