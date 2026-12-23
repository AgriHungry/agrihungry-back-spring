package com.agrihungry.watch.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.watch.domain.WatchCommands.GroupCreate;
import com.agrihungry.watch.domain.WatchCommands.ItemDraft;
import com.agrihungry.watch.domain.WatchCommands.ItemPatch;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 계약 4장 본문 검증(DB 없음). */
class WatchRequestParserTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Test
    @DisplayName("WG-2: 이름·메모 앞뒤 공백 제거, 빈 메모는 null, items 생략·null은 빈 목록")
    void create() {
        GroupCreate parsed = WatchRequestParser.create(
                Map.of(
                        "name",
                        "　 12월 출하 \t",
                        "items",
                        List.of(item("3211", 101, "2026-12-24", "  1차 "), item("3211", 102, "2026-12-10", " "))),
                TODAY);
        assertThat(parsed.name()).isEqualTo("12월 출하");
        assertThat(parsed.items())
                .containsExactly(
                        new ItemDraft("3211", 101, LocalDate.of(2026, 12, 24), "1차"),
                        new ItemDraft("3211", 102, TODAY, null));

        Map<String, Object> nullItems = new HashMap<>();
        nullItems.put("name", "x");
        nullItems.put("items", null);
        assertThat(WatchRequestParser.create(nullItems, TODAY).items()).isEmpty();
        assertThat(WatchRequestParser.create(Map.of("name", "x"), TODAY).items())
                .isEmpty();
    }

    @Test
    @DisplayName("이름: 코드포인트로 1~30자(이모지 30개 허용), 짝 없는 서로게이트 거부")
    void nameLength() {
        String emoji = "🍅".repeat(30);
        assertThat(WatchRequestParser.rename(Map.of("name", emoji))).isEqualTo(emoji);
        assertThat(fields(() -> WatchRequestParser.rename(Map.of("name", emoji + "a"))))
                .containsExactly("name");
        assertThat(fields(() -> WatchRequestParser.rename(Map.of("name", "a\uD83C"))))
                .containsExactly("name");
        assertThat(fields(() -> WatchRequestParser.rename(Map.of()))).containsExactly("name");
    }

    @Test
    @DisplayName("항목 오류는 items[i].필드로 모아 내린다")
    void itemErrorsArePositioned() {
        Map<String, Object> body = Map.of(
                "name",
                "",
                "items",
                List.of(item("3211", 101, "2026-12-24", null), Map.of("itemId", "101", "shipDate", "2026-12-09")));
        assertThat(fields(() -> WatchRequestParser.create(body, TODAY)))
                .containsExactly("name", "items[1].regionCode", "items[1].itemId", "items[1].shipDate");
    }

    @Test
    @DisplayName("itemId: JSON 정수(Integer·Long·BigInteger 범위 안)만, 출하일: 오늘~오늘+365일")
    void itemIdAndShipDate() {
        assertThat(WatchRequestParser.item(item("3211", BigInteger.valueOf(7), "2027-12-10", null), TODAY)
                        .shipDate())
                .isEqualTo(LocalDate.of(2027, 12, 10));
        assertThat(fields(() -> WatchRequestParser.item(
                        item("3211", new BigInteger("9223372036854775808"), "2026-12-10", null), TODAY)))
                .containsExactly("itemId");
        assertThat(fields(() -> WatchRequestParser.item(item("3211", -1, "2026-12-10", null), TODAY)))
                .containsExactly("itemId");
        assertThat(fields(() -> WatchRequestParser.item(item("3211", 1, "2027-12-11", null), TODAY)))
                .containsExactly("shipDate");
        assertThat(fields(() -> WatchRequestParser.item(item("3211", 1, "2026-12-09", null), TODAY)))
                .containsExactly("shipDate");
    }

    @Test
    @DisplayName("WG-7: 보낸 필드만, label null은 지우기, 둘 다 없으면 400")
    void patch() {
        Map<String, Object> clear = new HashMap<>();
        clear.put("label", null);
        assertThat(WatchRequestParser.patch(clear, TODAY)).isEqualTo(new ItemPatch(null, true, null));
        assertThat(WatchRequestParser.patch(Map.of("shipDate", "2026-12-31"), TODAY))
                .isEqualTo(new ItemPatch(LocalDate.of(2026, 12, 31), false, null));
        assertThat(WatchRequestParser.patch(Map.of("label", "  "), TODAY)).isEqualTo(new ItemPatch(null, true, null));
        assertThat(fields(() -> WatchRequestParser.patch(Map.of("other", 1), TODAY)))
                .containsExactly("shipDate");
        assertThat(fields(() -> WatchRequestParser.patch(Map.of("label", "가".repeat(21)), TODAY)))
                .containsExactly("label");
    }

    @Test
    @DisplayName("글자를 받는 칸(name·regionCode·label)의 NUL은 거부한다")
    void rejectsNul() {
        assertThat(fields(() -> WatchRequestParser.rename(Map.of("name", "a\u0000"))))
                .containsExactly("name");
        assertThat(fields(() -> WatchRequestParser.create(Map.of("name", "\u0000"), TODAY)))
                .containsExactly("name");
        assertThat(fields(() -> WatchRequestParser.create(
                        Map.of("name", "x", "items", List.of(item("32\u000011", 101, "2026-12-24", "1\u0000차"))),
                        TODAY)))
                .containsExactly("items[0].regionCode", "items[0].label");
        assertThat(fields(() -> WatchRequestParser.item(item("3211\u0000", 101, "2026-12-24", null), TODAY)))
                .containsExactly("regionCode");
        assertThat(fields(() -> WatchRequestParser.item(item("3211", 101, "2026-12-24", "\u0000"), TODAY)))
                .containsExactly("label");
        assertThat(fields(() -> WatchRequestParser.patch(Map.of("label", "a\u0000b"), TODAY)))
                .containsExactly("label");
    }

    private static Map<String, Object> item(String region, Object itemId, String shipDate, String label) {
        Map<String, Object> item = new HashMap<>();
        item.put("regionCode", region);
        item.put("itemId", itemId);
        item.put("shipDate", shipDate);
        if (label != null) {
            item.put("label", label);
        }
        return item;
    }

    private static List<String> fields(Runnable call) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(InvalidRequestException.class);
        return ((InvalidRequestException) thrown)
                .getErrors().stream().map(FieldErrorDetail::field).toList();
    }

    @Test
    @DisplayName("items가 31개면 items 오류 하나")
    void tooManyItems() {
        List<Map<String, Object>> items = java.util.stream.IntStream.range(0, 31)
                .mapToObj(i -> item("3211", 1, TODAY.plusDays(i).toString(), null))
                .toList();
        assertThatThrownBy(() -> WatchRequestParser.create(Map.of("name", "x", "items", items), TODAY))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(fields(() -> WatchRequestParser.create(Map.of("name", "x", "items", items), TODAY)))
                .containsExactly("items");
    }
}
