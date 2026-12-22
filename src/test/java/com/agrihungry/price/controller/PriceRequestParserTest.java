package com.agrihungry.price.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.price.controller.PriceRequestParser.PredictionQuery;
import com.agrihungry.price.controller.PriceRequestParser.SeriesQuery;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PriceRequestParserTest {

    @Test
    @DisplayName("I-4: 기간은 둘 다 생략(빈 값 포함)하거나 둘 다 지정한다")
    void predictions_optionalRange() {
        PredictionQuery omitted = new PredictionQuery("3211", 1L, null, null);
        assertThat(PriceRequestParser.predictions("1", "3211", null, null)).isEqualTo(omitted);
        assertThat(PriceRequestParser.predictions("1", "3211", "", " ")).isEqualTo(omitted);
        assertThat(PriceRequestParser.predictions("1", "3211", "2026-11-21", "2026-11-21"))
                .isEqualTo(new PredictionQuery("3211", 1L, LocalDate.of(2026, 11, 21), LocalDate.of(2026, 11, 21)));
    }

    @Test
    @DisplayName("I-4: 한쪽만 지정·역전·형식 오류·4년 초과·필수 누락은 필드별 400")
    void predictions_errors() {
        assertThat(fields(() -> PriceRequestParser.predictions("1", "3211", "2026-11-21", null)))
                .containsExactly("to");
        assertThat(fields(() -> PriceRequestParser.predictions("1", "3211", "", "2026-11-21")))
                .containsExactly("from");
        assertThat(fields(() -> PriceRequestParser.predictions("1", "3211", "2026-11-22", "2026-11-21")))
                .containsExactly("from");
        assertThat(fields(() -> PriceRequestParser.predictions("1", "3211", "2026-02-30", "2026-11-21")))
                .containsExactly("from");
        assertThat(fields(() -> PriceRequestParser.predictions("1", "3211", "2026-11-21", "2030-11-22")))
                .containsExactly("to");
        assertThat(PriceRequestParser.predictions("1", "3211", "2026-11-21", "2030-11-21")
                        .to())
                .isEqualTo(LocalDate.of(2030, 11, 21));
        assertThat(fields(() -> PriceRequestParser.predictions(null, null, null, null)))
                .containsExactly("itemId", "region");
    }

    @Test
    @DisplayName("정상 값은 그대로 파싱하고 region은 다듬지 않는다")
    void series_valid() {
        SeriesQuery q = PriceRequestParser.series("12", "3211", "2026-11-01", "2026-11-30");
        assertThat(q).isEqualTo(new SeriesQuery("3211", 12L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));
    }

    @Test
    @DisplayName("from == to(하루)는 허용한다")
    void series_sameDay() {
        assertThat(PriceRequestParser.series("1", "3211", "2026-11-20", "2026-11-20")
                        .from())
                .isEqualTo(LocalDate.of(2026, 11, 20));
    }

    @Test
    @DisplayName("모두 누락되면 네 필드 오류를 한 번에 돌려준다")
    void series_allMissing() {
        assertThat(fields(() -> PriceRequestParser.series(null, " ", "", null)))
                .containsExactly("itemId", "region", "from", "to");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "+1", "1.0", " 1", "01", "99999999999999999999"})
    @DisplayName("itemId는 양의 10진 정수만 허용한다")
    void series_badItemId(String itemId) {
        assertThat(fields(() -> PriceRequestParser.series(itemId, "3211", "2026-11-01", "2026-11-02")))
                .containsExactly("itemId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-01", "2026-02-30", "20261101", "2026-1-1", "2026-11-01T00:00"})
    @DisplayName("날짜는 YYYY-MM-DD 실제 달력 날짜만 허용한다")
    void series_badDate(String from) {
        assertThat(fields(() -> PriceRequestParser.series("1", "3211", from, "2026-11-02")))
                .containsExactly("from");
    }

    @Test
    @DisplayName("from > to는 400")
    void series_reversed() {
        assertThat(fields(() -> PriceRequestParser.series("1", "3211", "2026-11-02", "2026-11-01")))
                .containsExactly("from");
    }

    @Test
    @DisplayName("기간은 최대 4년: from+4년까지 허용, 하루라도 넘으면 400")
    void series_maxRange() {
        assertThat(PriceRequestParser.series("1", "3211", "2022-11-20", "2026-11-20")
                        .to())
                .isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(fields(() -> PriceRequestParser.series("1", "3211", "2022-11-20", "2026-11-21")))
                .containsExactly("to");
    }

    @Test
    @DisplayName("region 단독 검증: 공백만 있는 값은 누락과 같다")
    void region_blank() {
        assertThat(fields(() -> PriceRequestParser.region("   "))).containsExactly("region");
        assertThat(PriceRequestParser.region("3211")).isEqualTo("3211");
    }

    private static List<String> fields(Runnable call) {
        InvalidRequestException e = catchThrowableOfType(InvalidRequestException.class, call::run);
        assertThat(e).isNotNull();
        return e.getErrors().stream().map(FieldErrorDetail::field).toList();
    }
}
