package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;
import static com.agrihungry.price.load.PriceLoadInputs.text;

import com.agrihungry.price.load.PriceLoadInputs.SeriesId;
import com.agrihungry.price.load.mapper.PriceWriteMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * ML {@code kamis-freeze-market} 고정 표본({@code manifest.json} + {@code market_rows.csv})을 읽어 지역·품목·날짜 대표값으로 모은다. ML은 대표값 파일을 내보내지
 * 않으므로 ML {@code preprocessing/region_daily.py}({@code REGION_MEDIAN_V1_PROVISIONAL}, 실험용)의 계산과 중단 조건을 따른다: 그날 유효 시장 가격의 정확한
 * 중앙값, UNKNOWN 시장은 별도 시장, 모두 {@code -}면 MISSING, 원천 행이 없는 날은 행 없음. 하나라도 어긋나면 아무것도 고치지 않고 입력 전체를 거부한다.
 *
 * <p>표본 형식에는 수집 실패를 날짜로 표현하는 값이 없어 {@code COLLECTION_FAILED}는 만들지 않는다.
 */
class ActualSnapshotReader {

    private static final String ROWS_FILE = "market_rows.csv";

    private static final List<String> REQUIRED_COLUMNS = List.of(
            "request_country_code",
            "request_category_code",
            "request_item_code",
            "request_kind_code",
            "request_rank_code",
            "request_convert_kg_yn",
            "request_start",
            "request_end",
            "unit",
            "unit_status",
            "identity_status",
            "row_type",
            "date_status",
            "obs_date",
            "src_marketname",
            "market_code",
            "market_code_status",
            "price_status",
            "price_krw",
            "disposition");

    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern MARKET_CODE = Pattern.compile("[0-9]{7}");

    /** {@code DECIMAL(14,4)}의 정수부 자릿수. */
    private static final int MAX_INTEGER_DIGITS = 10;

    private static final int MAX_MARKET_COUNT = 65_535;

    record Snapshot(String manifestSha256, String rowsSha256, int rows, List<Day> days) {}

    /** {@code code}가 {@code null}이면 공식 코드 미확인(UNKNOWN) 시장. */
    record Market(String name, String code) {}

    /** {@code price}가 {@code null}이면 MISSING. {@code markets}는 중앙값에 쓴 유효 시장. */
    record Day(SeriesId series, LocalDate date, BigDecimal price, List<Market> markets, int dashCount)
            implements PriceWriteMapper.DailyValue {

        @Override
        public String status() {
            return price != null ? "TRADED" : "MISSING";
        }

        String location() {
            return series.location() + " date=" + date;
        }
    }

    private record Cell(SeriesId series, LocalDate date, Map<Market, BigDecimal> prices) {}

    Snapshot read(Path directory) {
        byte[] manifestBytes = PriceLoadInputs.read(directory.resolve("manifest.json"), "SNAPSHOT_FILES_MISSING");
        byte[] rowBytes = PriceLoadInputs.read(directory.resolve(ROWS_FILE), "SNAPSHOT_FILES_MISSING");
        JsonNode manifest = PriceLoadInputs.json(manifestBytes, "MANIFEST_INVALID");
        String rowsSha = PriceLoadInputs.sha256(rowBytes);
        requireManifest(manifest, rowsSha);

        List<List<String>> table = csv(PriceLoadInputs.utf8(rowBytes, "ROWS_INVALID_ENCODING"));
        require(!table.isEmpty(), "CSV_TRUNCATED");
        List<String> header = table.getFirst();
        require(new HashSet<>(header).size() == header.size(), "CSV_DUPLICATE_COLUMN");
        require(header.containsAll(REQUIRED_COLUMNS), "MISSING_COLUMNS");
        int rows = table.size() - 1;
        require(rows > 0, "EMPTY_SNAPSHOT");
        require(manifest.path("counts").path("market_rows").asInt(-1) == rows, "ROW_COUNT_MISMATCH");

        Map<String, Cell> cells = new TreeMap<>();
        for (int n = 1; n <= rows; n++) {
            List<String> values = table.get(n);
            require(values.size() == header.size(), "CSV_COLUMN_COUNT", "row=" + n);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), values.get(i));
            }
            add(cells, row, "row=" + n);
        }
        return new Snapshot(
                PriceLoadInputs.sha256(manifestBytes),
                rowsSha,
                rows,
                cells.values().stream().map(ActualSnapshotReader::day).toList());
    }

    private static void requireManifest(JsonNode manifest, String rowsSha) {
        require(manifest.path("snapshot_schema").asInt(-1) == 1, "UNSUPPORTED_SNAPSHOT_SCHEMA");
        JsonNode source = manifest.path("source");
        require(
                "KAMIS".equals(text(source, "name"))
                        && "periodRetailProductList".equals(text(source, "action"))
                        && "RETAIL".equals(text(source, "price_type"))
                        && "KRW".equals(text(source, "currency")),
                "SOURCE_NOT_KAMIS_RETAIL");
        require("N".equals(text(manifest.path("fixed_params"), "p_convert_kg_yn")), "CONVERT_KG_NOT_N");
        require(rowsSha.equals(text(manifest.path("outputs_sha256"), ROWS_FILE)), "CHECKSUM_MISMATCH");
    }

    private static void add(Map<String, Cell> cells, Map<String, String> row, String at) {
        require("MARKET".equals(row.get("row_type")), "NOT_MARKET_ROW", at);
        require("VALID".equals(row.get("date_status")), "DATE_NOT_VALID", at);
        require("N".equals(row.get("request_convert_kg_yn")), "CONVERT_KG_NOT_N", at);
        require("MATCH".equals(row.get("identity_status")), "IDENTITY_MISMATCH", at);
        require("MATCH".equals(row.get("unit_status")), "UNIT_MISMATCH", at);
        SeriesId series = PriceLoadInputs.series(
                row.get("request_country_code"),
                row.get("request_category_code"),
                row.get("request_item_code"),
                row.get("request_kind_code"),
                row.get("request_rank_code"),
                row.get("unit"),
                at);
        LocalDate date = PriceLoadInputs.date(row.get("obs_date"), "INVALID_DATE", at);
        LocalDate start = PriceLoadInputs.date(row.get("request_start"), "INVALID_DATE", at);
        LocalDate end = PriceLoadInputs.date(row.get("request_end"), "INVALID_DATE", at);
        require(!date.isBefore(start) && !date.isAfter(end), "DATE_OUT_OF_REQUEST_RANGE", at);

        Market market = market(row, at);
        BigDecimal price = price(row, at);
        Cell cell = cells.computeIfAbsent(
                series.sortKey() + "|" + date, k -> new Cell(series, date, new LinkedHashMap<>()));
        require(!cell.prices().containsKey(market), "DUPLICATE_MARKET_DAY", at);
        cell.prices().put(market, price);
        require(cell.prices().size() <= MAX_MARKET_COUNT, "MARKET_COUNT_OUT_OF_RANGE", at);
    }

    private static Market market(Map<String, String> row, String at) {
        String name = row.get("src_marketname");
        // 원문 그대로 저장한다(트림·정규화 없음). 컬럼에 들어가지 않으면 자르지 않고 거부한다.
        require(!name.isBlank() && name.codePointCount(0, name.length()) <= 100, "INVALID_MARKET_NAME", at);
        String code = row.get("market_code");
        return switch (row.get("market_code_status")) {
            case "OFFICIAL_TABLE" -> {
                require(MARKET_CODE.matcher(code).matches(), "INVALID_MARKET_CODE", at);
                yield new Market(name, code);
            }
            case "UNKNOWN" -> {
                require(code.isEmpty(), "UNKNOWN_MARKET_WITH_CODE", at);
                yield new Market(name, null);
            }
            default -> throw new PriceLoadException("BAD_MARKET_CODE_STATUS", at);
        };
    }

    /** {@code -}는 {@code null}(0 아님). 그 밖에는 양의 정수 원만 받는다. */
    private static BigDecimal price(Map<String, String> row, String at) {
        String disposition = row.get("disposition");
        require("OBSERVATION".equals(disposition) || "NULL_PRICE".equals(disposition), "NOT_ACCEPTED_DISPOSITION", at);
        String status = row.get("price_status");
        require("VALID".equals(status) || "DASH".equals(status), "UNKNOWN_PRICE_STATUS", at);
        require("VALID".equals(status) == "OBSERVATION".equals(disposition), "DISPOSITION_PRICE_STATUS_MISMATCH", at);
        String raw = row.get("price_krw").strip();
        if ("DASH".equals(status)) {
            require(raw.isEmpty(), "DASH_WITH_PRICE", at);
            return null;
        }
        require(DIGITS.matcher(raw).matches(), "VALID_WITHOUT_INTEGER_PRICE", at);
        BigDecimal value = new BigDecimal(raw);
        require(value.signum() > 0, "NONPOSITIVE_PRICE", at);
        require(value.precision() <= MAX_INTEGER_DIGITS, "PRICE_OUT_OF_RANGE", at);
        return value;
    }

    private static Day day(Cell cell) {
        List<Market> valid = cell.prices().keySet().stream()
                .filter(m -> cell.prices().get(m) != null)
                .sorted(Comparator.comparing(Market::name).thenComparing(m -> m.code() == null ? "" : m.code()))
                .toList();
        List<BigDecimal> sorted =
                valid.stream().map(cell.prices()::get).sorted().toList();
        BigDecimal median = null;
        if (!sorted.isEmpty()) {
            int mid = sorted.size() / 2;
            // 정수 가격의 중앙값은 분모가 1 또는 2라 BigDecimal 나눗셈이 정확하다(소수 첫째 자리 이하).
            median = sorted.size() % 2 == 1
                    ? sorted.get(mid)
                    : sorted.get(mid - 1).add(sorted.get(mid)).divide(BigDecimal.valueOf(2));
        }
        return new Day(cell.series(), cell.date(), median, valid, cell.prices().size() - valid.size());
    }

    /** RFC 4180 CSV(따옴표·줄바꿈 포함 필드). 마지막 줄바꿈이 없으면 잘린 파일로 본다. */
    static List<List<String>> csv(String text) {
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
        require(!quoted && field.isEmpty() && fields.isEmpty(), "CSV_TRUNCATED");
        return table;
    }
}
