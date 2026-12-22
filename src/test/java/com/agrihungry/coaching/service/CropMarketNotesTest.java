package com.agrihungry.coaching.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.tool.PriceTool;
import com.agrihungry.price.dto.PriceResponses.Item;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 시세 메모의 고정 문장. 가격 도구는 대역이며 값은 지어낸 값이다. */
class CropMarketNotesTest {

    @Test
    @DisplayName("100g·150g 품목의 메모 문장은 그 단위를 그대로 말한다")
    void sentenceCarriesTheUnit() {
        for (String unit : List.of("100g", "150g")) {
            PriceTool tool = mock(PriceTool.class);
            when(tool.name()).thenReturn("get_price_change");
            when(tool.execute(any(), anyString())).thenReturn("{}");
            when(tool.evidence(any()))
                    .thenReturn(List.of(new Evidence(
                            105,
                            "바나나",
                            "3214",
                            "강릉",
                            "비교",
                            LocalDate.parse("2026-12-07"),
                            "RETAIL",
                            "KAMIS",
                            "KAMIS 소매가",
                            350L,
                            unit,
                            300L,
                            LocalDate.parse("2026-11-30"),
                            50L)));
            CropMarketNotes notes = new CropMarketNotes(List.of(tool), Clock.systemUTC());

            assertThat(notes.of(1L, new Item(105, "바나나", "바나나", "상품", unit), "3214"))
                    .get()
                    .satisfies(note -> assertThat(note.text())
                            .startsWith("강릉 바나나 " + unit + " 소매가(KAMIS 소매가)는 12월 7일에 350원이었어요."));
        }
    }
}
