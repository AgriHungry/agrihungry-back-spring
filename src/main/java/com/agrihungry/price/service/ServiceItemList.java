package com.agrihungry.price.service;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * BE가 버전 관리하는 서비스 제공 목록({@value #RESOURCE}). ML도 같은 파일을 읽는다. 형식은 {@code docs/price/price-read-api.md} 6.4장.
 *
 * <p>읽기는 엄격하다. 없는 필드·모르는 필드·중복 키·타입 불일치·앞뒤 공백·빈 목록·중복 품목·중복 조합·선언하지 않은 itemId·조합 없는 품목은 모두
 * {@link IllegalStateException}이다. 일부만 읽고 넘어가지 않는다. DB 카탈로그와의 대조는 {@link ServiceListRegionItemAvailability}가 한다.
 */
public record ServiceItemList(
        String listVersion,
        LocalDate effectiveDate,
        ApprovalStatus approvalStatus,
        String evidence,
        List<Item> items,
        List<Combination> combinations) {

    public static final String RESOURCE = "price/service-actual-list.json";

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** {@code approval_status}가 가질 수 있는 두 값. 그 밖의 값(대소문자 다름 포함)은 형식 오류다. */
    public enum ApprovalStatus {
        PENDING("pending"),
        APPROVED("approved");

        private final String value;

        ApprovalStatus(String value) {
            this.value = value;
        }

        /** 파일에 쓰는 값. */
        public String value() {
            return value;
        }

        private static ApprovalStatus of(String raw) {
            for (ApprovalStatus status : values()) {
                if (status.value.equals(raw)) {
                    return status;
                }
            }
            throw invalid("approval_status는 pending 또는 approved여야 합니다: '" + raw + "'");
        }
    }

    /** {@code ref}는 사람이 읽는 참조 이름이며 ID가 아니다. 원천 다섯 값은 {@code price_item}의 같은 이름 열과 정확히 같아야 한다. */
    public record Item(
            String ref,
            long itemId,
            String categoryCode,
            String productCode,
            String varietyCode,
            String gradeCode,
            String unit) {}

    /** {@code active=false}인 조합은 제공하지 않는다. */
    public record Combination(String regionCode, long itemId, boolean active) {}

    public ServiceItemList {
        items = List.copyOf(items);
        combinations = List.copyOf(combinations);
    }

    /** 저장소에 포함된 목록. */
    public static ServiceItemList bundled() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return parse(in.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException("제공 목록을 읽을 수 없습니다: " + RESOURCE, e);
        }
    }

    public static ServiceItemList parse(byte[] json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (JacksonException e) {
            throw invalid("JSON을 해석할 수 없습니다: " + e.getOriginalMessage());
        }
        requireFields(
                root, "root", "list_version", "effective_date", "approval_status", "evidence", "items", "combinations");

        List<Item> items = new ArrayList<>();
        Set<Long> itemIds = new HashSet<>();
        Set<String> refs = new HashSet<>();
        Set<List<String>> sources = new HashSet<>();
        for (JsonNode node : array(root, "items")) {
            requireFields(
                    node,
                    "items[]",
                    "ref",
                    "item_id",
                    "category_code",
                    "product_code",
                    "variety_code",
                    "grade_code",
                    "unit");
            Item item = new Item(
                    text(node, "ref"),
                    id(node),
                    text(node, "category_code"),
                    text(node, "product_code"),
                    text(node, "variety_code"),
                    text(node, "grade_code"),
                    text(node, "unit"));
            require(itemIds.add(item.itemId()), "item_id가 중복됩니다: " + item.itemId());
            require(refs.add(item.ref()), "ref가 중복됩니다: " + item.ref());
            require(
                    sources.add(List.of(
                            item.categoryCode(),
                            item.productCode(),
                            item.varietyCode(),
                            item.gradeCode(),
                            item.unit())),
                    "원천 코드·단위가 중복됩니다: item_id=" + item.itemId());
            items.add(item);
        }

        List<Combination> combinations = new ArrayList<>();
        Set<String> pairs = new HashSet<>();
        Set<Long> used = new LinkedHashSet<>();
        for (JsonNode node : array(root, "combinations")) {
            requireFields(node, "combinations[]", "source_region_code", "item_id", "active");
            JsonNode active = node.get("active");
            require(active.isBoolean(), "active는 true 또는 false여야 합니다");
            Combination combination = new Combination(text(node, "source_region_code"), id(node), active.asBoolean());
            require(itemIds.contains(combination.itemId()), "조합의 item_id가 items에 없습니다: " + combination.itemId());
            require(
                    pairs.add(combination.regionCode() + "\n" + combination.itemId()),
                    "조합이 중복됩니다: " + combination.regionCode() + " × " + combination.itemId());
            used.add(combination.itemId());
            combinations.add(combination);
        }
        require(used.size() == itemIds.size(), "조합이 하나도 없는 품목이 있습니다");

        String date = text(root, "effective_date");
        LocalDate effectiveDate;
        try {
            effectiveDate = LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw invalid("effective_date는 YYYY-MM-DD여야 합니다: '" + date + "'");
        }
        return new ServiceItemList(
                text(root, "list_version"),
                effectiveDate,
                ApprovalStatus.of(text(root, "approval_status")),
                text(root, "evidence"),
                items,
                combinations);
    }

    private static void requireFields(JsonNode node, String where, String... fields) {
        require(node != null && node.isObject(), where + "는 객체여야 합니다");
        Set<String> actual = new HashSet<>(node.propertyNames());
        require(
                actual.equals(Set.of(fields)),
                where + "의 필드는 정확히 " + List.of(fields) + "여야 합니다: " + node.propertyNames());
    }

    private static JsonNode array(JsonNode node, String field) {
        JsonNode value = node.get(field);
        require(value.isArray() && !value.isEmpty(), field + "는 비어 있지 않은 배열이어야 합니다");
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        require(value.isString(), field + "는 문자열이어야 합니다");
        String text = value.asString();
        require(!text.isEmpty() && text.equals(text.strip()), field + "는 비어 있거나 앞뒤 공백이 있을 수 없습니다: '" + text + "'");
        return text;
    }

    private static long id(JsonNode node) {
        JsonNode value = node.get("item_id");
        require(value.isIntegralNumber() && value.canConvertToLong() && value.asLong() > 0, "item_id는 양의 정수여야 합니다");
        return value.asLong();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw invalid(message);
        }
    }

    private static IllegalStateException invalid(String message) {
        return new IllegalStateException("제공 목록(" + RESOURCE + ") 형식 오류: " + message);
    }
}
