package com.agrihungry.price.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.agrihungry.price.ServiceCatalogFixture;
import com.agrihungry.price.acceptance.FrozenRetailSample.Item;
import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import com.agrihungry.price.domain.PriceDataOrigin;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검증된 표본을 {@link FrozenRetailSeeder}로 <b>일회용</b> MySQL에 넣고 I-0~I-3 응답을 대조하는 공통 절차. 하위 클래스가 DB, 지역별 허용 목록(설정), 자료 출처 선언을
 * 준다.
 */
abstract class AbstractFrozenRetailPriceAcceptance {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbc;

    /** {@link #accept}가 적재했으면 표본 밖에도 남아 있는 초기 카탈로그 지역(코드 → 이름). */
    private Map<String, String> initialRegions = Map.of();

    private boolean seeded;

    @AfterEach
    void removeSeededRows() {
        if (seeded) {
            FrozenRetailSeeder.deleteSeeded(jdbc);
            FrozenRetailSeeder.requireInitialState(jdbc);
        }
    }

    /** 이 하위 클래스의 설정({@code app.price.read-api.data-origin})에 해당하는 출처. */
    protected abstract PriceDataOrigin declaredOrigin();

    /** 적재 → DB 대조 → API 대조. */
    protected void accept(FrozenRetailSample sample, Pins pins) throws Exception {
        assertThat(sample.marketRows).isEqualTo(pins.marketRows());
        assertThat(sample.dashRows).isEqualTo(pins.dashRows());
        assertThat(sample.days.stream().filter(d -> d.price() != null)).hasSize(pins.tradedDays());
        assertThat(sample.days.stream().filter(d -> d.price() == null)).hasSize(pins.missingDays());
        assertThat(FrozenRetailSample.digest(sample.aggregateLines())).isEqualTo(pins.aggregateSha256());

        FrozenRetailSeeder.requireInitialState(jdbc);
        seeded = true;
        initialRegions = ServiceCatalogFixture.REGIONS.stream()
                .collect(Collectors.toMap(ServiceCatalogFixture.Region::code, ServiceCatalogFixture.Region::name));
        FrozenRetailSeeder.seed(jdbc, sample);
        assertThat(FrozenRetailSample.digest(FrozenRetailSeeder.storedAggregateLines(jdbc)))
                .as("DB에 저장된 대표값이 표본의 대표값과 같다")
                .isEqualTo(pins.aggregateSha256());
        assertThat(FrozenRetailSample.digest(apiLines(sample, pins)))
                .as("I-2·I-3 응답이 따로 계산한 기대값과 같다")
                .isEqualTo(pins.apiSha256());
    }

    /** I-0·I-1은 바로 대조하고, I-2·I-3의 값은 {@code S|L|O|OI} 줄로 모은다. */
    protected List<String> apiLines(FrozenRetailSample sample, Pins pins) throws Exception {
        Map<Item, Long> itemIds = FrozenRetailSeeder.itemIds(sample);
        Map<Long, Item> byId = new HashMap<>();
        itemIds.forEach((item, id) -> byId.put(id, item));
        List<String> lines = new ArrayList<>();

        List<String> regions = new ArrayList<>();
        json(get("/api/v1/price-regions"))
                .forEach(r -> regions.add(
                        r.get("regionCode").asString() + "=" + r.get("name").asString()));
        // I-0은 활성 지역 전체이며 지역 ID 오름차순이다. 시더가 초기 카탈로그에 없는 표본 지역에 1번부터 ID를 주므로
        // 그 지역이 (표본의 지역코드 순서대로) 먼저, 초기 카탈로그 지역이 ID 순서(기존 5곳 먼저)로 뒤에 온다.
        Map<String, String> expectedRegions = new LinkedHashMap<>();
        sample.regions.forEach((code, name) -> {
            if (!initialRegions.containsKey(code)) {
                expectedRegions.put(code, name);
            }
        });
        if (!initialRegions.isEmpty()) {
            ServiceCatalogFixture.REGIONS.forEach(r -> expectedRegions.put(r.code(), r.name()));
        }
        assertThat(regions)
                .containsExactlyElementsOf(expectedRegions.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .toList());

        for (String region : sample.regions.keySet()) {
            List<Item> offered = FrozenRetailSeeder.offeredItems(sample, region);
            List<String> listed = new ArrayList<>();
            json(get("/api/v1/items").param("region", region))
                    .forEach(i -> listed.add(String.join(
                            "|",
                            i.get("itemId").asString(),
                            i.get("name").asString(),
                            i.get("kind").asString(),
                            i.get("grade").asString(),
                            i.get("unit").asString())));
            assertThat(listed)
                    .containsExactlyElementsOf(offered.stream()
                            .map(i -> String.join(
                                    "|",
                                    itemIds.get(i).toString(),
                                    i.productName(),
                                    i.varietyName(),
                                    i.gradeName(),
                                    i.unit()))
                            .toList());

            JsonNode overview = json(get("/api/v1/prices/latest").param("region", region));
            assertProvenanceFields(overview);
            lines.add("O|" + region + "|" + value(overview, "baseDate"));
            for (JsonNode row : overview.get("items")) {
                Item item = byId.get(row.get("item").get("itemId").asLong());
                assertThat(value(row, "unit")).isEqualTo(item.unit());
                lines.add("OI|" + region + "|" + item.codes() + "|" + priced(row) + "|" + compared(row));
            }

            for (Item item : offered) {
                JsonNode series = json(get("/api/v1/prices")
                        .param("region", region)
                        .param("itemId", itemIds.get(item).toString())
                        .param("from", pins.from().toString())
                        .param("to", pins.to().toString()));
                assertProvenanceFields(series);
                assertThat(value(series, "unit")).isEqualTo(item.unit());
                String prefix = "|" + region + "|" + item.codes() + "|";
                for (JsonNode row : series.get("prices")) {
                    lines.add("S" + prefix + value(row, "date") + "|" + priced(row));
                }
                JsonNode latest = series.get("latest");
                lines.add("L" + prefix + value(latest, "date") + "|" + priced(latest) + "|" + compared(latest));
            }
        }
        return lines;
    }

    /** {@code source}는 설정 선언, {@code priceType}은 고정 상수라 원천 증거가 아니다(증거는 표본 검증 사슬). 수집 시각은 저장 위치가 없어 null이어야 한다. */
    private void assertProvenanceFields(JsonNode body) {
        assertThat(value(body, "source")).isEqualTo(declaredOrigin().source());
        assertThat(value(body, "priceType")).isEqualTo("RETAIL");
        assertThat(value(body, "currency")).isEqualTo("KRW");
        assertThat(body.has("collectedAt")).isTrue();
        assertThat(body.get("collectedAt").isNull()).isTrue();
    }

    private static String priced(JsonNode row) {
        return value(row, "status") + "|" + value(row, "price");
    }

    private static String compared(JsonNode row) {
        JsonNode rate = row.get("changeRate");
        return value(row, "comparisonDate")
                + "|"
                + value(row, "changeAmount")
                + "|"
                + (rate.isNull() ? "" : rate.decimalValue().setScale(1).toPlainString());
    }

    /** 키는 있어야 하고, null은 빈 문자열. */
    private static String value(JsonNode node, String field) {
        JsonNode value = node.get(field);
        assertThat(value).as(field).isNotNull();
        return value.isNull() ? "" : value.asString();
    }

    protected JsonNode json(MockHttpServletRequestBuilder request) throws Exception {
        var response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
