package com.agrihungry.price.load;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 적재 기록({@code *.result.json})에 가격 원값이 없음을 우연에 걸리지 않게 확인한다.
 *
 * <p>기록 전체 문자열에서 짧은 숫자를 찾으면 시각의 소수 자리·해시·UUID에 같은 숫자가 우연히 나와 가끔 실패한다. 그래서 두 가지로 나눠 확인한다.
 * (1) 필드 이름이 {@link PriceLoadJournal}이 쓰는 허용 목록 안에 있다 — 가격을 담을 수 있는 새 필드가 생기면 실패한다.
 * (2) 값이 정해져 있지 않은 필드(시각·ID·해시)를 뺀 나머지 값에 가격 원값이 없다.
 */
public final class PriceLoadReportAssertions {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 기록 최상위 필드({@code PriceLoadJournal.record}). */
    private static final Set<String> TOP_LEVEL = Set.of(
            "loadId",
            "kind",
            "dataOrigin",
            "productionApproval",
            "startedAt",
            "declared",
            "outcome",
            "errorCode",
            "errorLocation",
            "finishedAt",
            "details");

    /** {@code declared}: ActualLoadService·PredictionLoadService가 넣는 실행 선언값. */
    private static final Set<String> DECLARED = Set.of(
            "calcRuleVersion",
            "scope",
            "listVersion",
            "batchKey",
            "modelVersion",
            "generatedAt",
            "intervals",
            "artifactId");

    /** {@code details}: 건수·해시·상태. */
    private static final Set<String> DETAILS = Set.of(
            "manifestSha256",
            "marketRowsSha256",
            "marketRows",
            "days",
            "inserted",
            "recovered",
            "unchanged",
            "marketsInserted",
            "seriesLoaded",
            "seriesSkipped",
            "listSeriesNotInSample",
            "daysSkipped",
            "missingListSeries",
            "artifactSha256",
            "baseDate",
            "outcome",
            "results",
            "batchId",
            "batchKey",
            "modelVersion",
            "generatedAt",
            "predictionInterval",
            "evaluationId",
            "batchStatus");

    /** 실행마다 달라지는 값이라 숫자가 우연히 겹칠 수 있는 최상위 필드. */
    private static final Set<String> VOLATILE_TOP_LEVEL = Set.of("loadId", "startedAt", "finishedAt");

    private PriceLoadReportAssertions() {}

    public static void assertNoPriceValues(String reportJson, String... priceValues) {
        assertNoPriceValues(JSON.readTree(reportJson), priceValues);
    }

    public static void assertNoPriceValues(JsonNode report, String... priceValues) {
        assertThat(report.isObject()).isTrue();
        assertThat(names(report)).as("기록 최상위 필드").isSubsetOf(TOP_LEVEL);
        if (report.has("declared")) {
            assertThat(names(report.get("declared"))).as("declared 필드").isSubsetOf(DECLARED);
        }
        if (report.has("details")) {
            assertThat(names(report.get("details"))).as("details 필드").isSubsetOf(DETAILS);
        }

        ObjectNode stable = ((ObjectNode) report).deepCopy();
        VOLATILE_TOP_LEVEL.forEach(stable::remove);
        if (stable.get("details") instanceof ObjectNode details) {
            // 해시는 16진수라 짧은 숫자가 우연히 나온다. 값이 아니라 이름·존재만 확인한다(위 허용 목록).
            Set<String> hashes = new HashSet<>();
            names(details).stream().filter(n -> n.endsWith("Sha256")).forEach(hashes::add);
            hashes.forEach(details::remove);
        }
        assertThat(stable.toString()).as("시각·ID·해시를 뺀 기록").doesNotContain(priceValues);
    }

    private static Set<String> names(JsonNode node) {
        return new HashSet<>(node.propertyNames());
    }
}
