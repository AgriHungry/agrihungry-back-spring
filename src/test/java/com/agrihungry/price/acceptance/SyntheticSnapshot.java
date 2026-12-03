package com.agrihungry.price.acceptance;

import com.agrihungry.price.acceptance.FrozenRetailSample.Pins;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import tools.jackson.databind.json.JsonMapper;

/**
 * 고정 표본과 같은 <b>파일 형식</b>의 <b>합성</b> 표본. KAMIS 데이터가 아니다(지역·품목·시장·가격 모두 지어낸 값). 원천 선언 칸은 검증 코드를 통과·거부시키려고
 * 같은 형식을 쓸 뿐 수집 증거가 아니다. CI에서 검증·적재·API 대조 절차가 동작하는지만 본다.
 *
 * <p>지역 9101: 품목가(1kg) 11-02 두 시장 1000·1001 / 11-03 행 없음 / 11-04 모두 {@code -} / 11-05 1100·UNKNOWN 시장 1,200. 품목나(10개) 11-04 5000.
 * 지역 9102: 품목가 11-04 2000 / 11-05 {@code -}.
 */
final class SyntheticSnapshot {

    static final String UNKNOWN_MARKET = "합성 \"미확인\", 시장";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String A = "|900|901|01|04|1kg|";
    private static final String B = "|900|902|01|04|10개|";

    private static final List<String> AGGREGATE = List.of(
            "9101" + A + "2026-11-02|TRADED|1000.5000|2|0|9910001;9910002",
            "9101" + A + "2026-11-04|MISSING||0|2|",
            "9101" + A + "2026-11-05|TRADED|1150.0000|2|0|9910001;UNKNOWN:" + UNKNOWN_MARKET,
            "9101" + B + "2026-11-04|TRADED|5000.0000|1|0|9910001",
            "9102" + A + "2026-11-04|TRADED|2000.0000|1|0|9920001",
            "9102" + A + "2026-11-05|MISSING||0|1|");

    // 손으로 계산한 기대 응답: 1000.5 → 1001(HALF_UP), 1150 − 1001 = 149, 149 / 1001 = 14.9%.
    private static final List<String> API = List.of(
            "S|9101" + A + "2026-11-02|TRADED|1001",
            "S|9101" + A + "2026-11-04|MISSING|",
            "S|9101" + A + "2026-11-05|TRADED|1150",
            "L|9101" + A + "2026-11-05|TRADED|1150|2026-11-02|149|14.9",
            "S|9101" + B + "2026-11-04|TRADED|5000",
            "L|9101" + B + "2026-11-04|TRADED|5000|||",
            "S|9102" + A + "2026-11-04|TRADED|2000",
            "S|9102" + A + "2026-11-05|MISSING|",
            "L|9102" + A + "2026-11-05|MISSING||||",
            "O|9101|2026-11-05",
            "OI|9101" + A + "TRADED|1150|2026-11-02|149|14.9",
            "O|9102|2026-11-05",
            "OI|9102" + A + "MISSING||||");

    final Path snapshotDir;
    final Path runDir;
    final Pins pins;

    private SyntheticSnapshot(Path snapshotDir, Path runDir, Pins pins) {
        this.snapshotDir = snapshotDir;
        this.runDir = runDir;
        this.pins = pins;
    }

    static SyntheticSnapshot write(Path root) {
        return write(root, "RETAIL", UnaryOperator.identity(), UnaryOperator.identity());
    }

    /** 해시를 계산하기 <b>전에</b> 내용을 바꿔, 해시가 맞아도 거부해야 하는 입력을 만든다. */
    static SyntheticSnapshot write(
            Path root, String priceType, UnaryOperator<String> csvEdit, UnaryOperator<String> responseEdit) {
        Map<String, Object> source = Map.of(
                "name", "KAMIS", "action", "periodRetailProductList", "price_type", priceType, "currency", "KRW");
        Path snapshotDir = root.resolve("snapshot");
        Path runDir = root.resolve("run");

        String catalog = JSON.writeValueAsString(Map.of(
                "source",
                source,
                "regions",
                List.of(
                        region("9101", "합성지역가", market("9910001", "합성시장1"), market("9910002", "합성시장2")),
                        region("9102", "합성지역나", market("9920001", "합성시장1"))),
                "items",
                List.of(item("syn-a", "901", "1kg", "합성품목가"), item("syn-b", "902", "10개", "합성품목나"))));

        List<String> csv = new ArrayList<>();
        csv.add("item_key,request_country_code,request_category_code,request_item_code,request_kind_code,"
                + "request_rank_code,source_artifact,source_row_index,row_type,src_itemname,src_kindname,"
                + "src_countyname,src_marketname,src_price,obs_date,date_status,price_krw,price_status,unit,"
                + "unit_status,identity_status,market_code,market_code_status,disposition");
        Map<String, String> responses = new LinkedHashMap<>();
        responses.put(
                "a.json",
                response(
                        csv,
                        "a.json",
                        "syn-a",
                        "9101",
                        "합성지역가",
                        List.of(
                                row("11/02", "합성시장1", "1,000", "9910001"),
                                row("11/02", "합성시장2", "1,001", "9910002"),
                                row("11/04", "합성시장1", "-", "9910001"),
                                row("11/04", "합성시장2", "-", "9910002"),
                                row("11/05", "합성시장1", "1,100", "9910001"),
                                row("11/05", UNKNOWN_MARKET, "1,200", ""))));
        responses.put(
                "b.json",
                response(csv, "b.json", "syn-b", "9101", "합성지역가", List.of(row("11/04", "합성시장1", "5,000", "9910001"))));
        responses.put(
                "c.json",
                response(
                        csv,
                        "c.json",
                        "syn-a",
                        "9102",
                        "합성지역나",
                        List.of(row("11/04", "합성시장1", "2,000", "9920001"), row("11/05", "합성시장1", "-", "9920001"))));

        String rows = csvEdit.apply(String.join("\r\n", csv) + "\r\n");
        String observations = "synthetic\r\n";
        put(snapshotDir.resolve("market_rows.csv"), rows);
        put(snapshotDir.resolve("market_observations.csv"), observations);
        put(runDir.resolve("catalog.json"), catalog);
        List<Map<String, String>> artifacts = new ArrayList<>();
        responses.forEach((name, body) -> {
            String edited = responseEdit.apply(body);
            put(runDir.resolve("raw").resolve(name), edited);
            artifacts.add(Map.of("artifact", name, "sha256", sha(edited)));
        });
        String manifest = JSON.writeValueAsString(Map.of(
                "snapshot_id", "SYNTHETIC_FIXTURE_NOT_KAMIS_DATA",
                "source", source,
                "fixed_params", Map.of("p_convert_kg_yn", "N"),
                "outputs_sha256", Map.of("market_rows.csv", sha(rows)),
                "upstream",
                        Map.of(
                                "run_dir_files_sha256",
                                Map.of("catalog.json", sha(catalog)),
                                "raw_artifacts",
                                artifacts)));
        put(snapshotDir.resolve("manifest.json"), manifest);

        Pins pins = new Pins(
                sha(manifest),
                sha(rows),
                sha(observations),
                9,
                3,
                4,
                2,
                FrozenRetailSample.digest(AGGREGATE),
                FrozenRetailSample.digest(API),
                LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30));
        return new SyntheticSnapshot(snapshotDir, runDir, pins);
    }

    private record Row(String regday, String market, String price, String code) {}

    private static Row row(String regday, String market, String price, String code) {
        return new Row(regday, market, price, code);
    }

    private static String response(
            List<String> csv, String artifact, String key, String region, String county, List<Row> rows) {
        String product = "syn-a".equals(key) ? "901" : "902";
        String unit = "syn-a".equals(key) ? "1kg" : "10개";
        String name = "syn-a".equals(key) ? "합성품목가" : "합성품목나";
        String kindName = "합성품종(" + unit + ")";
        List<Map<String, String>> items = new ArrayList<>();
        for (Row r : rows) {
            boolean dash = "-".equals(r.price());
            csv.add(java.util.stream.Stream.of(
                            key,
                            region,
                            "900",
                            product,
                            "01",
                            "04",
                            artifact,
                            Integer.toString(items.size()),
                            "MARKET",
                            name,
                            kindName,
                            county,
                            r.market(),
                            r.price(),
                            "2026-" + r.regday().replace('/', '-'),
                            "VALID",
                            dash ? "" : r.price().replace(",", ""),
                            dash ? "DASH" : "VALID",
                            unit,
                            "MATCH",
                            "MATCH",
                            r.code(),
                            r.code().isEmpty() ? "UNKNOWN" : "OFFICIAL_TABLE",
                            dash ? "NULL_PRICE" : "OBSERVATION")
                    .map(v -> '"' + v.replace("\"", "\"\"") + '"')
                    .collect(Collectors.joining(",")));
            items.add(Map.of(
                    "itemname",
                    name,
                    "kindname",
                    kindName,
                    "countyname",
                    county,
                    "marketname",
                    r.market(),
                    "yyyy",
                    "2026",
                    "regday",
                    r.regday(),
                    "price",
                    r.price()));
        }
        Map<String, String> condition = Map.of(
                "p_countycode", region,
                "p_itemcategorycode", "900",
                "p_itemcode", product,
                "p_kindcode", "01",
                "p_productrankcode", "04",
                "p_convert_kg_yn", "N",
                "p_startday", "2026-11-01",
                "p_endday", "2026-11-30");
        return JSON.writeValueAsString(Map.of("condition", Map.of("item", condition), "data", Map.of("item", items)));
    }

    private static Map<String, Object> region(String code, String name, Object... markets) {
        return Map.of("country_code", code, "name", name, "markets", List.of(markets));
    }

    private static Map<String, String> market(String code, String name) {
        return Map.of("market_code", code, "name", name);
    }

    private static Map<String, String> item(String key, String product, String unit, String name) {
        return Map.of(
                "key", key,
                "category_code", "900",
                "item_code", product,
                "kind_code", "01",
                "rank_code", "04",
                "unit", unit,
                "item_name", name,
                "kind_name", "합성품종",
                "rank_name", "합성등급");
    }

    private static String sha(String text) {
        return FrozenRetailSample.sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void put(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
