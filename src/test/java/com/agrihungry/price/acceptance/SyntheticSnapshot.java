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

    /** 표본의 식별 값. 시장·가격·날짜는 모든 모양이 같은 지어낸 값이다. */
    private record Product(
            String categoryCode,
            String productCode,
            String varietyCode,
            String unit,
            String productName,
            String varietyName,
            String gradeName) {

        String codes() {
            return String.join("|", "", categoryCode, productCode, varietyCode, "04", unit, "");
        }
    }

    private record Shape(String regionA, String nameA, String regionB, String nameB, Product a, Product b) {}

    private static final Shape SYNTHETIC = new Shape(
            "9101",
            "합성지역가",
            "9102",
            "합성지역나",
            new Product("900", "901", "01", "1kg", "합성품목가", "합성품종", "합성등급"),
            new Product("900", "902", "01", "10개", "합성품목나", "합성품종", "합성등급"));

    /** 식별 값만 초기 카탈로그의 춘천·강릉, 양파·사과 후지다. */
    private static final Shape ON_INITIAL_CATALOG = new Shape(
            "3211",
            "춘천",
            "3214",
            "강릉",
            new Product("200", "245", "00", "1kg", "양파", "양파", "상품"),
            new Product("400", "411", "05", "10개", "사과", "후지", "상품"));

    private static List<String> aggregate(Shape s) {
        String a = s.a().codes();
        String b = s.b().codes();
        return List.of(
                s.regionA() + a + "2026-11-02|TRADED|1000.5000|2|0|9910001;9910002",
                s.regionA() + a + "2026-11-04|MISSING||0|2|",
                s.regionA() + a + "2026-11-05|TRADED|1150.0000|2|0|9910001;UNKNOWN:" + UNKNOWN_MARKET,
                s.regionA() + b + "2026-11-04|TRADED|5000.0000|1|0|9910001",
                s.regionB() + a + "2026-11-04|TRADED|2000.0000|1|0|9920001",
                s.regionB() + a + "2026-11-05|MISSING||0|1|");
    }

    // 손으로 계산한 기대 응답: 1000.5 → 1001(HALF_UP), 1150 − 1001 = 149, 149 / 1001 = 14.9%.
    private static List<String> api(Shape s) {
        String a = s.a().codes();
        String b = s.b().codes();
        String first = s.regionA();
        String second = s.regionB();
        return List.of(
                "S|" + first + a + "2026-11-02|TRADED|1001",
                "S|" + first + a + "2026-11-04|MISSING|",
                "S|" + first + a + "2026-11-05|TRADED|1150",
                "L|" + first + a + "2026-11-05|TRADED|1150|2026-11-02|149|14.9",
                "S|" + first + b + "2026-11-04|TRADED|5000",
                "L|" + first + b + "2026-11-04|TRADED|5000|||",
                "S|" + second + a + "2026-11-04|TRADED|2000",
                "S|" + second + a + "2026-11-05|MISSING|",
                "L|" + second + a + "2026-11-05|MISSING||||",
                "O|" + first + "|2026-11-05",
                "OI|" + first + a + "TRADED|1150|2026-11-02|149|14.9",
                "O|" + second + "|2026-11-05",
                "OI|" + second + a + "MISSING||||");
    }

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

    /**
     * 지역 두 곳과 품목 두 개의 <b>식별 값만</b> 초기 카탈로그(춘천·강릉, 양파·사과 후지)와 같은 표본. 시장·가격·날짜는 지어낸 값이며 KAMIS 값이 아니다. 인수
     * 도구가 초기 행을 다시 쓰는 경로를 보려는 것이다.
     */
    static SyntheticSnapshot writeOnInitialCatalog(Path root) {
        return write(root, ON_INITIAL_CATALOG, "RETAIL", UnaryOperator.identity(), UnaryOperator.identity());
    }

    /** 해시를 계산하기 <b>전에</b> 내용을 바꿔, 해시가 맞아도 거부해야 하는 입력을 만든다. */
    static SyntheticSnapshot write(
            Path root, String priceType, UnaryOperator<String> csvEdit, UnaryOperator<String> responseEdit) {
        return write(root, SYNTHETIC, priceType, csvEdit, responseEdit);
    }

    private static SyntheticSnapshot write(
            Path root,
            Shape shape,
            String priceType,
            UnaryOperator<String> csvEdit,
            UnaryOperator<String> responseEdit) {
        Map<String, Object> source = Map.of(
                "name", "KAMIS", "action", "periodRetailProductList", "price_type", priceType, "currency", "KRW");
        Path snapshotDir = root.resolve("snapshot");
        Path runDir = root.resolve("run");

        String catalog = JSON.writeValueAsString(Map.of(
                "source",
                source,
                "regions",
                List.of(
                        region(shape.regionA(), shape.nameA(), market("9910001", "합성시장1"), market("9910002", "합성시장2")),
                        region(shape.regionB(), shape.nameB(), market("9920001", "합성시장1"))),
                "items",
                List.of(item("syn-a", shape.a()), item("syn-b", shape.b()))));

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
                        shape.a(),
                        shape.regionA(),
                        shape.nameA(),
                        List.of(
                                row("11/02", "합성시장1", "1,000", "9910001"),
                                row("11/02", "합성시장2", "1,001", "9910002"),
                                row("11/04", "합성시장1", "-", "9910001"),
                                row("11/04", "합성시장2", "-", "9910002"),
                                row("11/05", "합성시장1", "1,100", "9910001"),
                                row("11/05", UNKNOWN_MARKET, "1,200", ""))));
        responses.put(
                "b.json",
                response(
                        csv,
                        "b.json",
                        "syn-b",
                        shape.b(),
                        shape.regionA(),
                        shape.nameA(),
                        List.of(row("11/04", "합성시장1", "5,000", "9910001"))));
        responses.put(
                "c.json",
                response(
                        csv,
                        "c.json",
                        "syn-a",
                        shape.a(),
                        shape.regionB(),
                        shape.nameB(),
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
                FrozenRetailSample.digest(aggregate(shape)),
                FrozenRetailSample.digest(api(shape)),
                LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 30));
        return new SyntheticSnapshot(snapshotDir, runDir, pins);
    }

    private record Row(String regday, String market, String price, String code) {}

    private static Row row(String regday, String market, String price, String code) {
        return new Row(regday, market, price, code);
    }

    private static String response(
            List<String> csv,
            String artifact,
            String key,
            Product product,
            String region,
            String county,
            List<Row> rows) {
        String unit = product.unit();
        String name = product.productName();
        String kindName = product.varietyName() + "(" + unit + ")";
        List<Map<String, String>> items = new ArrayList<>();
        for (Row r : rows) {
            boolean dash = "-".equals(r.price());
            csv.add(java.util.stream.Stream.of(
                            key,
                            region,
                            product.categoryCode(),
                            product.productCode(),
                            product.varietyCode(),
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
                "p_countycode",
                region,
                "p_itemcategorycode",
                product.categoryCode(),
                "p_itemcode",
                product.productCode(),
                "p_kindcode",
                product.varietyCode(),
                "p_productrankcode",
                "04",
                "p_convert_kg_yn",
                "N",
                "p_startday",
                "2026-11-01",
                "p_endday",
                "2026-11-30");
        return JSON.writeValueAsString(Map.of("condition", Map.of("item", condition), "data", Map.of("item", items)));
    }

    private static Map<String, Object> region(String code, String name, Object... markets) {
        return Map.of("country_code", code, "name", name, "markets", List.of(markets));
    }

    private static Map<String, String> market(String code, String name) {
        return Map.of("market_code", code, "name", name);
    }

    private static Map<String, String> item(String key, Product product) {
        return Map.of(
                "key", key,
                "category_code", product.categoryCode(),
                "item_code", product.productCode(),
                "kind_code", product.varietyCode(),
                "rank_code", "04",
                "unit", product.unit(),
                "item_name", product.productName(),
                "kind_name", product.varietyName(),
                "rank_name", product.gradeName());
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
