package com.agrihungry.price.load;

import com.agrihungry.price.ServiceCatalogFixture;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * 네 품목(배추·무·양파·사과 후지)의 <b>합성</b> 고정 표본. 지역·품목 식별 값만 실제 표본·초기 카탈로그의 코드와 같고 시장·날짜·가격은 지어낸 값이며 KAMIS 값이
 * 아니다. 적재기가 확인하는 열과 manifest 항목만 담는다.
 *
 * <p>지역 3211·3214 × 네 품목 = 8계열, 계열마다 이틀. 양파·사과는 {@code 합성중앙} 시장, 배추·무는 {@code 합성채소전용} 시장만 쓴다. 3214 양파의 첫날에는 공식 코드가
 * 없는 {@code C-유통} 값이 하나 더 있다(1000·1200 → 대표값 1100).
 *
 * <p>{@link #writeAddedItems}는 이 네 품목과 별개로 SCRUM-124가 더한 품목의 계열이다.
 */
public final class SyntheticFourItemSnapshot {

    public static final String SHARED_MARKET = "합성중앙";
    public static final String SKIPPED_ONLY_MARKET = "합성채소전용";
    public static final String UNKNOWN_MARKET = "C-유통";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String HEADER = "request_country_code,request_category_code,request_item_code,"
            + "request_kind_code,request_rank_code,request_convert_kg_yn,request_start,request_end,unit,unit_status,"
            + "identity_status,row_type,date_status,obs_date,src_marketname,market_code,market_code_status,"
            + "price_status,price_krw,disposition";

    private record Item(String category, String product, String variety, String unit, boolean offered) {}

    private static final List<Item> ITEMS = List.of(
            new Item("200", "211", "03", "1포기", false),
            new Item("200", "231", "03", "1개", false),
            new Item("200", "245", "00", "1kg", true),
            new Item("400", "411", "05", "10개", true));

    private SyntheticFourItemSnapshot() {}

    /** 네 품목 전체. */
    public static Path write(Path directory) {
        return write(directory, true);
    }

    /** 제공 목록에 없는 배추·무만. */
    public static Path writeUnofferedOnly(Path directory) {
        return write(directory, false);
    }

    /** SCRUM-124의 새 10품목: 3214·3211 전부와 3112 바나나. 3211 시금치와 3112 바나나는 제공 목록에 없는 조합이다. */
    public static Path writeAddedItems(Path directory) {
        List<String> rows = new ArrayList<>();
        for (var added : ServiceCatalogFixture.ITEMS) {
            if (added.id() < 105) {
                continue;
            }
            Item item = new Item(added.categoryCode(), added.productCode(), added.varietyCode(), added.unit(), true);
            List<String> regions = added.equals(ServiceCatalogFixture.BANANA)
                    ? List.of("3214", "3211", "3112")
                    : List.of("3214", "3211");
            for (String region : regions) {
                String code = region.substring(0, 2) + "00001";
                rows.add(row(region, item, "2026-11-02", SHARED_MARKET, code, "1000"));
                rows.add(row(region, item, "2026-11-03", SHARED_MARKET, code, "1500"));
            }
        }
        return save(directory, rows);
    }

    private static Path write(Path directory, boolean withOffered) {
        List<String> rows = new ArrayList<>();
        for (String region : List.of("3211", "3214")) {
            for (Item item : ITEMS) {
                if (item.offered() && !withOffered) {
                    continue;
                }
                String market = item.offered() ? SHARED_MARKET : SKIPPED_ONLY_MARKET;
                String code = region.substring(0, 2) + (item.offered() ? "00001" : "00002");
                rows.add(row(region, item, "2026-11-02", market, code, "1000"));
                rows.add(row(region, item, "2026-11-03", market, code, "1500"));
                if (region.equals("3214") && item.product().equals("245")) {
                    rows.add(row(region, item, "2026-11-02", UNKNOWN_MARKET, "", "1200"));
                }
            }
        }
        return save(directory, rows);
    }

    private static Path save(Path directory, List<String> rows) {
        String csv = HEADER + "\n" + String.join("\n", rows) + "\n";
        MlSyntheticOutputs.write(directory.resolve("market_rows.csv"), csv);
        MlSyntheticOutputs.write(
                directory.resolve("manifest.json"),
                JSON.writeValueAsString(Map.of(
                        "snapshot_schema",
                        1,
                        "source",
                        Map.of(
                                "name",
                                "KAMIS",
                                "action",
                                "periodRetailProductList",
                                "price_type",
                                "RETAIL",
                                "currency",
                                "KRW"),
                        "fixed_params",
                        Map.of("p_convert_kg_yn", "N"),
                        "outputs_sha256",
                        Map.of("market_rows.csv", PriceLoadInputs.sha256(csv.getBytes(StandardCharsets.UTF_8))),
                        "counts",
                        Map.of("market_rows", rows.size()))));
        return directory;
    }

    private static String row(String region, Item item, String date, String market, String code, String price) {
        return String.join(
                ",",
                region,
                item.category(),
                item.product(),
                item.variety(),
                "04",
                "N",
                "2026-11-01",
                "2026-11-30",
                item.unit(),
                "MATCH",
                "MATCH",
                "MARKET",
                "VALID",
                date,
                market,
                code,
                code.isEmpty() ? "UNKNOWN" : "OFFICIAL_TABLE",
                "VALID",
                price,
                "OBSERVATION");
    }
}
