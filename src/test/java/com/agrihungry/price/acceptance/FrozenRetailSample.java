package com.agrihungry.price.acceptance;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * <b>인수 재현 전용(테스트 코드, 서비스 적재기 아님).</b> ML 고정 MARKET 표본(agrihungry-ml {@code kamis-freeze-market} 출력)을 읽기 전용으로 검증하고
 * 지역 대표값으로 모은다. 파일을 쓰지 않고 네트워크를 쓰지 않는다. 값을 하나라도 증명하지 못하면 고치거나 채우지 않고 멈춘다.
 *
 * <p>검증 사슬: 호출자가 고정한 manifest·CSV SHA-256 → manifest의 원천 선언(소매 {@code periodRetailProductList}, KRW, kg 환산 없음) → run 파일·원본
 * 응답 SHA-256 → 표본의 모든 행이 원본 응답의 같은 위치 행과 같음 + 응답이 되돌려준 요청 코드·기간 → 품목·품종·등급·단위·지역·시장코드가 run의 카탈로그와 같음.
 *
 * <p>대표값은 ML {@code region_daily.py}의 {@code REGION_MEDIAN_V1_PROVISIONAL}(실험용, 서비스 규칙 버전 아님)과 같은 계산이다: 그날 유효 시장 가격의 정확한
 * 중앙값, UNKNOWN 시장은 별도 시장, 모두 {@code -}면 MISSING, 원천 행이 없는 날은 행 없음.
 */
final class FrozenRetailSample {

    static final String RULE_VERSION = "REGION_MEDIAN_V1_PROVISIONAL";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 어떤 바이트를 어떤 결과로 인정하는지. 실제 표본의 값은 {@link #REAL_SAMPLES}. */
    record Pins(
            String manifestSha256,
            String marketRowsSha256,
            String marketObservationsSha256,
            int marketRows,
            int dashRows,
            int tradedDays,
            int missingDays,
            String aggregateSha256,
            String apiSha256,
            LocalDate from,
            LocalDate to) {

        /**
         * {@code scrum39_20261130_market_v1}. 파일 해시·행 수는 ML {@code docs/scrum39-sample-findings.md}·{@code docs/scrum70-output-evidence.md} 기록과
         * 같다. 마지막 두 해시는 ML {@code region_daily.py}(ML dev {@code b247450})로 따로 계산한 기대값이며 가격 값 자체는 이 저장소에 두지 않는다.
         */
        static final Pins SCRUM39 = new Pins(
                "572db455d98764418c06876bd4554a105675cbd8611c3550fb41d593ab5d6ee1",
                "c29097fd8702f820ec24cc488f5f5c5c45b71f244e8496c40f022ad6789a2a2d",
                "4be722125474e8f1cd62d39e732699648b8d40e0f345c01b5496f59b14e2dad9",
                17427,
                1214,
                9995,
                0,
                "f5efb7c2d87e6346e7ec68ac6fdb9b259327221f0357aa396551ea9d7ddcfa8c",
                "6c4d63e3798973d98cc6a74b1b07d8bbcf22ff99696bb6075865801c352701e0",
                LocalDate.of(2022, 11, 30),
                LocalDate.of(2026, 11, 29));

        /**
         * {@code scrum77_20261204_market_v1}. ML run {@code scrum77-20261204}(KAMIS 소매 20건, 요청 기간 2026-11-28~12-03, 2026-12-04 수집)을 ML
         * {@code kamis-freeze-market}(ML {@code fc82faf})으로 고정한 표본이다. 파일 해시는 그 출력이고, 마지막 두 해시는 {@link #SCRUM39}의 두 값을
         * 재현하는 같은 별도 스크립트(ML {@code region_daily.py} + HALF_UP·D33)로 계산한 기대값이다. 가격 값은 이 저장소에 두지 않는다.
         */
        static final Pins SCRUM77_20261204 = new Pins(
                "43f315fc73c83ea5ae89a670e5d47869e53fb4ab9f4f336af601cd9a118403d0",
                "ed49f394e8f7af449a074cedc0ed242467fad6698c26219064a48e67d2af755e",
                "8c3ed79b24dd5ae9cc599fe579bf0e73f5f0ec683c19723379291f2a58997c91",
                128,
                3,
                80,
                0,
                "4c774bb917b10fbe65751a1a5f28e22f4db8c1cba009a092ba4bb067505cb075",
                "f14c0eabe290c7bbf6317d9f40250b955a2e3400686424a733824e492c9b18f3",
                LocalDate.of(2026, 11, 28),
                LocalDate.of(2026, 12, 3));

        /** 실제 표본으로 인정하는 고정값. 여기 없는 바이트는 실제 표본으로 받지 않는다. */
        static final List<Pins> REAL_SAMPLES = List.of(SCRUM39, SCRUM77_20261204);

        /**
         * {@code manifest.json}의 SHA-256이 같은 실제 표본 고정값. 없으면 {@code SHA256_MISMATCH:manifest.json}. 고른 뒤에도 {@link #load}가 나머지
         * 파일·원본을 모두 다시 대조한다.
         */
        static Pins realSampleFor(Path snapshotDir) {
            String manifest = sha256(read(snapshotDir.resolve("manifest.json")));
            return REAL_SAMPLES.stream()
                    .filter(p -> p.manifestSha256().equals(manifest))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("SHA256_MISMATCH:manifest.json"));
        }
    }

    record Item(
            String key,
            String categoryCode,
            String productCode,
            String varietyCode,
            String gradeCode,
            String unit,
            String productName,
            String varietyName,
            String gradeName) {

        String codes() {
            return String.join("|", categoryCode, productCode, varietyCode, gradeCode, unit);
        }
    }

    /** {@code code}가 {@code null}이면 공식 코드 미확인(UNKNOWN) 시장이다. 코드를 추정하지 않는다. */
    record Market(String regionCode, String name, String code) {

        String token() {
            return code != null ? code : "UNKNOWN:" + name;
        }
    }

    /** 지역·품목·날짜의 대표값. {@code price}가 {@code null}이면 MISSING. */
    record Day(String regionCode, Item item, LocalDate date, BigDecimal price, List<Market> markets, int dashCount) {

        String status() {
            return price != null ? "TRADED" : "MISSING";
        }
    }

    /** 지역코드 → 지역명. */
    final Map<String, String> regions;

    /** 표본에 나온 품목, run 카탈로그 순서. */
    final List<Item> items;

    final List<Market> markets;
    final List<Day> days;
    final int marketRows;
    final int dashRows;

    private FrozenRetailSample(
            Map<String, String> regions,
            List<Item> items,
            List<Market> markets,
            List<Day> days,
            int marketRows,
            int dashRows) {
        this.regions = regions;
        this.items = items;
        this.markets = markets;
        this.days = days;
        this.marketRows = marketRows;
        this.dashRows = dashRows;
    }

    static FrozenRetailSample load(Path snapshotDir, Path runDir, Pins pins) {
        byte[] manifestBytes = pinned(snapshotDir.resolve("manifest.json"), pins.manifestSha256());
        byte[] rowBytes = pinned(snapshotDir.resolve("market_rows.csv"), pins.marketRowsSha256());
        pinned(snapshotDir.resolve("market_observations.csv"), pins.marketObservationsSha256());

        JsonNode manifest = JSON.readTree(manifestBytes);
        require(
                pins.marketRowsSha256().equals(text(manifest.path("outputs_sha256"), "market_rows.csv")),
                "MANIFEST_OUTPUT_MISMATCH");
        requireRetail(manifest.path("source"));
        require("N".equals(text(manifest.path("fixed_params"), "p_convert_kg_yn")), "CONVERT_KG_NOT_N");

        for (var file : manifest.path("upstream").path("run_dir_files_sha256").properties()) {
            pinned(runDir.resolve(file.getKey()), file.getValue().asString());
        }
        JsonNode catalog = JSON.readTree(read(runDir.resolve("catalog.json")));
        requireRetail(catalog.path("source"));

        Map<String, JsonNode> raw = new LinkedHashMap<>();
        for (JsonNode artifact : manifest.path("upstream").path("raw_artifacts")) {
            byte[] bytes = pinned(runDir.resolve("raw").resolve(text(artifact, "artifact")), text(artifact, "sha256"));
            raw.put(text(artifact, "artifact"), JSON.readTree(bytes));
        }

        Map<String, JsonNode> catalogRegions = new LinkedHashMap<>();
        catalog.path("regions").forEach(r -> catalogRegions.put(text(r, "country_code"), r));
        Map<String, Item> catalogItems = new LinkedHashMap<>();
        for (JsonNode i : catalog.path("items")) {
            catalogItems.put(
                    text(i, "key"),
                    new Item(
                            text(i, "key"),
                            text(i, "category_code"),
                            text(i, "item_code"),
                            text(i, "kind_code"),
                            text(i, "rank_code"),
                            text(i, "unit"),
                            text(i, "item_name"),
                            text(i, "kind_name"),
                            text(i, "rank_name")));
        }

        Map<String, String> regions = new TreeMap<>();
        Map<String, Item> usedItems = new LinkedHashMap<>();
        Map<String, Market> markets = new TreeMap<>();
        Map<String, Cell> cells = new TreeMap<>();
        int dashRows = 0;
        List<Map<String, String>> rows = Csv.records(new String(rowBytes, StandardCharsets.UTF_8));
        for (Map<String, String> row : rows) {
            require(
                    "MARKET".equals(row.get("row_type"))
                            && "VALID".equals(row.get("date_status"))
                            && "MATCH".equals(row.get("identity_status"))
                            && "MATCH".equals(row.get("unit_status")),
                    "ROW_NOT_ACCEPTED");
            Item item = catalogItems.get(row.get("item_key"));
            require(
                    item != null
                            && item.categoryCode().equals(row.get("request_category_code"))
                            && item.productCode().equals(row.get("request_item_code"))
                            && item.varietyCode().equals(row.get("request_kind_code"))
                            && item.gradeCode().equals(row.get("request_rank_code"))
                            && item.unit().equals(row.get("unit"))
                            && row.get("src_kindname").endsWith("(" + item.unit() + ")")
                            && item.productName().equals(row.get("src_itemname")),
                    "ITEM_OR_UNIT_NOT_IN_CATALOG");
            String regionCode = row.get("request_country_code");
            JsonNode region = catalogRegions.get(regionCode);
            require(region != null && text(region, "name").equals(row.get("src_countyname")), "REGION_NOT_IN_CATALOG");
            requireSourceRow(raw.get(row.get("source_artifact")), row);

            String name = row.get("src_marketname");
            String official = null;
            for (JsonNode m : region.path("markets")) {
                if (name.equals(text(m, "name"))) {
                    official = text(m, "market_code");
                }
            }
            String expectedStatus = official != null ? "OFFICIAL_TABLE" : "UNKNOWN";
            require(
                    expectedStatus.equals(row.get("market_code_status"))
                            && (official != null ? official : "").equals(row.get("market_code")),
                    "MARKET_CODE_NOT_FROM_CATALOG");
            Market market = new Market(regionCode, name, official);
            markets.put(regionCode + "|" + name, market);
            regions.put(regionCode, text(region, "name"));
            usedItems.put(item.key(), item);

            LocalDate date = LocalDate.parse(row.get("obs_date"));
            Cell cell = cells.computeIfAbsent(
                    regionCode + "|" + item.codes() + "|" + date, k -> new Cell(regionCode, item, date));
            BigDecimal price = price(row);
            require(!cell.prices.containsKey(market), "DUPLICATE_MARKET_DAY");
            cell.prices.put(market, price);
            if (price == null) {
                dashRows++;
            }
        }

        List<Item> ordered = catalogItems.values().stream()
                .filter(i -> usedItems.containsKey(i.key()))
                .toList();
        return new FrozenRetailSample(
                regions,
                ordered,
                List.copyOf(markets.values()),
                cells.values().stream().map(Cell::day).toList(),
                rows.size(),
                dashRows);
    }

    private static final class Cell {
        private final String regionCode;
        private final Item item;
        private final LocalDate date;
        private final Map<Market, BigDecimal> prices = new LinkedHashMap<>();

        private Cell(String regionCode, Item item, LocalDate date) {
            this.regionCode = regionCode;
            this.item = item;
            this.date = date;
        }

        private Day day() {
            List<Market> valid = prices.keySet().stream()
                    .filter(m -> prices.get(m) != null)
                    .sorted(Comparator.comparing(Market::token))
                    .toList();
            List<BigDecimal> sorted = valid.stream().map(prices::get).sorted().toList();
            BigDecimal median = null;
            if (!sorted.isEmpty()) {
                int mid = sorted.size() / 2;
                // 정수 가격의 중앙값은 분모가 1 또는 2라 BigDecimal 나눗셈이 정확하다.
                median = sorted.size() % 2 == 1
                        ? sorted.get(mid)
                        : sorted.get(mid - 1).add(sorted.get(mid)).divide(BigDecimal.valueOf(2));
            }
            return new Day(regionCode, item, date, median, valid, prices.size() - valid.size());
        }
    }

    /** {@code -}는 {@code null}(0 아님). 그 밖에는 양의 정수 원만 받는다. */
    private static BigDecimal price(Map<String, String> row) {
        String status = row.get("price_status");
        String value = row.get("price_krw");
        if ("DASH".equals(status)) {
            require(
                    "NULL_PRICE".equals(row.get("disposition"))
                            && value.isEmpty()
                            && "-".equals(row.get("src_price").strip()),
                    "DASH_ROW_INVALID");
            return null;
        }
        require(
                "VALID".equals(status)
                        && "OBSERVATION".equals(row.get("disposition"))
                        && value.matches("[1-9][0-9]*")
                        && value.equals(row.get("src_price").replace(",", "").strip()),
                "PRICE_ROW_INVALID");
        return new BigDecimal(value);
    }

    private static void requireSourceRow(JsonNode response, Map<String, String> row) {
        require(response != null, "SOURCE_ARTIFACT_NOT_PINNED");
        JsonNode condition = response.path("condition").path("item");
        require(
                row.get("request_country_code").equals(text(condition, "p_countycode"))
                        && row.get("request_category_code").equals(text(condition, "p_itemcategorycode"))
                        && row.get("request_item_code").equals(text(condition, "p_itemcode"))
                        && row.get("request_kind_code").equals(text(condition, "p_kindcode"))
                        && row.get("request_rank_code").equals(text(condition, "p_productrankcode"))
                        && "N".equals(text(condition, "p_convert_kg_yn"))
                        && row.get("obs_date").compareTo(text(condition, "p_startday")) >= 0
                        && row.get("obs_date").compareTo(text(condition, "p_endday")) <= 0,
                "ROW_DOES_NOT_MATCH_REQUEST");
        JsonNode source = response.path("data").path("item").path(Integer.parseInt(row.get("source_row_index")));
        require(
                row.get("src_itemname").equals(text(source, "itemname"))
                        && row.get("src_kindname").equals(text(source, "kindname"))
                        && row.get("src_countyname").equals(text(source, "countyname"))
                        && row.get("src_marketname").equals(text(source, "marketname"))
                        && row.get("src_price").equals(text(source, "price"))
                        && row.get("obs_date")
                                .equals(text(source, "yyyy") + "-"
                                        + text(source, "regday").replace('/', '-')),
                "ROW_DOES_NOT_MATCH_SOURCE");
    }

    private static void requireRetail(JsonNode source) {
        require(
                "KAMIS".equals(text(source, "name"))
                        && "periodRetailProductList".equals(text(source, "action"))
                        && "RETAIL".equals(text(source, "price_type"))
                        && "KRW".equals(text(source, "currency")),
                "SOURCE_NOT_KAMIS_RETAIL");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    private static byte[] pinned(Path file, String expectedSha256) {
        byte[] bytes = read(file);
        require(sha256(bytes).equals(expectedSha256), "SHA256_MISMATCH:" + file.getFileName());
        return bytes;
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 줄을 정렬해 LF로 이은 SHA-256. 순서와 무관한 결과 대조에 쓴다. */
    static String digest(List<String> lines) {
        StringBuilder text = new StringBuilder();
        lines.stream().sorted().forEach(line -> text.append(line).append('\n'));
        return sha256(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 대표값 한 줄: 식별·날짜·상태·정확한 가격(소수 4자리)·유효 시장 수·{@code -} 시장 수·사용 시장. */
    List<String> aggregateLines() {
        List<String> lines = new ArrayList<>();
        for (Day d : days) {
            lines.add(String.join(
                    "|",
                    d.regionCode(),
                    d.item().codes(),
                    d.date().toString(),
                    d.status(),
                    d.price() == null ? "" : d.price().setScale(4).toPlainString(),
                    Integer.toString(d.markets().size()),
                    Integer.toString(d.dashCount()),
                    String.join(";", d.markets().stream().map(Market::token).toList())));
        }
        return lines;
    }

    static void require(boolean condition, String code) {
        if (!condition) {
            throw new IllegalStateException(code);
        }
    }

    /** RFC 4180 CSV(따옴표·줄바꿈 포함 필드). 첫 줄은 열 이름. */
    static final class Csv {
        static List<Map<String, String>> records(String text) {
            List<List<String>> table = new ArrayList<>();
            List<String> fields = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted) {
                    if (c != '"') {
                        field.append(c);
                    } else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else if (c == '"') {
                    quoted = true;
                } else if (c == ',' || c == '\n') {
                    fields.add(field.toString());
                    field.setLength(0);
                    if (c == '\n') {
                        table.add(fields);
                        fields = new ArrayList<>();
                    }
                } else if (c != '\r') {
                    field.append(c);
                }
            }
            require(!quoted && field.isEmpty() && fields.isEmpty() && !table.isEmpty(), "CSV_TRUNCATED");
            List<String> header = table.getFirst();
            return table.stream()
                    .skip(1)
                    .map(values -> {
                        require(values.size() == header.size(), "CSV_COLUMN_COUNT");
                        Map<String, String> record = new LinkedHashMap<>();
                        for (int i = 0; i < header.size(); i++) {
                            record.put(header.get(i), values.get(i));
                        }
                        return record;
                    })
                    .toList();
        }
    }
}
