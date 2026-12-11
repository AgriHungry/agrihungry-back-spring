package com.agrihungry.price.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.price.ServiceCatalogFixture;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.ClassPathResource;

/** 제공 목록 파일의 내용과 엄격한 읽기. DB 대조는 {@link ServiceListRegionItemAvailabilityTest}. */
class ServiceItemListTest {

    @Test
    @DisplayName("저장소의 목록: service-actual-v3, 2026-12-11, approved, 원천 값이 정확한 12품목과 14지역 166조합(성남 바나나·춘천 시금치만 제외)")
    void bundledList() {
        ServiceItemList list = ServiceItemList.bundled();

        assertThat(list.listVersion()).isEqualTo("service-actual-v3");
        assertThat(list.effectiveDate()).isEqualTo(LocalDate.of(2026, 12, 11));
        assertThat(list.approvalStatus()).isEqualTo(ServiceItemList.ApprovalStatus.APPROVED);
        assertThat(list.evidence())
                .contains(
                        "scrum69-actual-catalog-handoff.md",
                        "BE 승인 고경민 2026-12-05",
                        "BE 승인: 고경민 2026-12-07",
                        "2026-12-07 KAMIS 조회",
                        "scrum121-item-expansion.md",
                        "2025-12-01~2026-11-30",
                        "3112×바나나",
                        "3211×시금치",
                        "강릉 3214",
                        "BE 승인 2026-12-11");
        assertThat(list.items())
                .containsExactlyElementsOf(List.of(
                        new ServiceItemList.Item("onion", 101, "200", "245", "00", "04", "1kg"),
                        new ServiceItemList.Item("apple", 102, "400", "411", "05", "04", "10개"),
                        new ServiceItemList.Item("banana", 105, "400", "418", "02", "04", "100g"),
                        new ServiceItemList.Item("garlic", 106, "200", "258", "01", "04", "1kg"),
                        new ServiceItemList.Item("carrot", 107, "200", "232", "01", "04", "1kg"),
                        new ServiceItemList.Item("tomato", 108, "200", "225", "00", "04", "1kg"),
                        new ServiceItemList.Item("sweetpotato", 109, "100", "151", "00", "04", "1kg"),
                        new ServiceItemList.Item("greenonion", 110, "200", "246", "00", "04", "1kg"),
                        new ServiceItemList.Item("spinach", 111, "200", "213", "00", "04", "100g"),
                        new ServiceItemList.Item("cheongyang", 112, "200", "242", "03", "04", "100g"),
                        new ServiceItemList.Item("lettuce", 113, "200", "214", "01", "04", "100g"),
                        new ServiceItemList.Item("enoki", 114, "300", "316", "00", "04", "150g")));
        assertThat(list.combinations())
                .containsExactlyElementsOf(ServiceCatalogFixture.REGIONS.stream()
                        .flatMap(r -> ServiceCatalogFixture.offeredIn(r.code()).stream()
                                .map(i -> new ServiceItemList.Combination(r.code(), i.id(), true)))
                        .toList());
        assertThat(list.combinations())
                .hasSize(166)
                .doesNotContain(
                        new ServiceItemList.Combination("3112", 105, true),
                        new ServiceItemList.Combination("3211", 111, true));
    }

    static Stream<Arguments> broken() {
        return Stream.of(
                edit("중복 조합", "\"3214\", \"item_id\": 101", "\"3211\", \"item_id\": 101", "조합이 중복"),
                edit("선언하지 않은 itemId", "\"3214\", \"item_id\": 101", "\"3214\", \"item_id\": 103", "items에 없습니다"),
                edit(
                        "중복 item_id",
                        "\"item_id\": 102, \"category_code\"",
                        "\"item_id\": 101, \"category_code\"",
                        "item_id가 중복"),
                edit("중복 ref", "\"ref\": \"apple\"", "\"ref\": \"onion\"", "ref가 중복"),
                edit(
                        "중복 원천 코드",
                        "\"400\", \"product_code\": \"411\", \"variety_code\": \"05\", \"grade_code\": \"04\", \"unit\": \"10개\"",
                        "\"200\", \"product_code\": \"245\", \"variety_code\": \"00\", \"grade_code\": \"04\", \"unit\": \"1kg\"",
                        "원천 코드·단위가 중복"),
                edit("모르는 필드", "\"list_version\"", "\"note\": \"x\", \"list_version\"", "필드는 정확히"),
                edit("빠진 필드", "\"ref\": \"onion\", ", "", "필드는 정확히"),
                edit("조합의 모르는 필드", "\"active\": true}", "\"active\": true, \"x\": 1}", "필드는 정확히"),
                edit("같은 키 두 번", "\"ref\": \"onion\", ", "\"ref\": \"onion\", \"ref\": \"onion\", ", "해석할 수 없습니다"),
                edit("숫자 코드", "\"variety_code\": \"00\"", "\"variety_code\": 0", "variety_code는 문자열"),
                edit(
                        "문자열 itemId",
                        "\"item_id\": 101, \"category_code\"",
                        "\"item_id\": \"101\", \"category_code\"",
                        "양의 정수"),
                edit(
                        "소수 itemId",
                        "\"item_id\": 101, \"category_code\"",
                        "\"item_id\": 101.5, \"category_code\"",
                        "양의 정수"),
                edit("문자열 active", "\"active\": true}", "\"active\": \"true\"}", "active는 true 또는 false"),
                edit("앞뒤 공백", "\"unit\": \"1kg\"", "\"unit\": \"1kg \"", "앞뒤 공백"),
                edit("빈 값", "\"service-actual-v3\"", "\"\"", "list_version"),
                edit("알 수 없는 승인 상태", "\"approved\"", "\"BE 승인 대기\"", "pending 또는 approved"),
                edit("승인 상태 대소문자", "\"approved\"", "\"Approved\"", "pending 또는 approved"),
                edit("승인 상태 앞뒤 공백", "\"approved\"", "\"approved \"", "앞뒤 공백"),
                edit("빈 승인 상태", "\"approved\"", "\"\"", "approval_status"),
                edit("불리언 승인 상태", "\"approved\"", "true", "approval_status는 문자열"),
                edit("날짜 형식", "\"2026-12-11\"", "\"2026/12/11\"", "YYYY-MM-DD"),
                edit("JSON 문법", "\"items\": [", "\"items\": ", "해석할 수 없습니다"),
                edit("뒤에 남은 내용", "  ]\n}", "  ]\n} {}", "해석할 수 없습니다"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("broken")
    @DisplayName("중복·선언하지 않은 item·형식 오류는 일부만 읽지 않고 실패한다")
    void brokenListFails(String name, String from, String to, String message) throws IOException {
        String original = original();
        assertThat(original).contains(from);

        assertThatThrownBy(() -> parse(original.replaceFirst(Pattern.quote(from), to)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(message);
    }

    @Test
    @DisplayName("pending은 승인 대기 상태로 읽는다")
    void pendingStatus() throws IOException {
        assertThat(parse(original().replace("\"approved\"", "\"pending\"")).approvalStatus())
                .isEqualTo(ServiceItemList.ApprovalStatus.PENDING);
    }

    @Test
    @DisplayName("빈 조합 목록, 조합이 없는 품목, 빈 문서는 실패한다")
    void emptyOrUnusedFails() throws IOException {
        String original = original();
        int combinations = original.indexOf("\"combinations\"");

        assertThatThrownBy(() -> parse(original.substring(0, combinations) + "\"combinations\": []\n}"))
                .hasMessageContaining("combinations는 비어 있지 않은 배열");
        // 102를 쓰는 조합을 모두 101의 새 지역 코드로 바꾸면 102는 선언만 된 품목이다.
        String unused = original;
        for (int i = 0; i < ServiceCatalogFixture.REGIONS.size(); i++) {
            String code = ServiceCatalogFixture.REGIONS.get(i).code();
            unused = unused.replace("\"" + code + "\", \"item_id\": 102", "\"" + (8001 + i) + "\", \"item_id\": 101");
        }
        String edited = unused;
        assertThatThrownBy(() -> parse(edited)).hasMessageContaining("조합이 하나도 없는 품목");
        assertThatThrownBy(() -> parse("")).isInstanceOf(IllegalStateException.class);
    }

    private static Arguments edit(String name, String from, String to, String message) {
        return Arguments.of(name, from, to, message);
    }

    private static String original() throws IOException {
        return new ClassPathResource(ServiceItemList.RESOURCE)
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static ServiceItemList parse(String json) {
        return ServiceItemList.parse(json.getBytes(StandardCharsets.UTF_8));
    }
}
