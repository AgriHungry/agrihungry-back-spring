package com.agrihungry.watch.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.watch.domain.WatchCommands.GroupCreate;
import com.agrihungry.watch.domain.WatchCommands.ItemDraft;
import com.agrihungry.watch.domain.WatchCommands.ItemPatch;
import com.agrihungry.watch.domain.WatchLimits;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * WG-2·WG-4·WG-6·WG-7 본문 검증(계약 4장). 생략과 {@code null}을 구분해야 하므로(WG-7 {@code label}) JSON 객체(Map)를 직접 읽는다. 알 수 없는 키는 무시한다. 실패는
 * 필드별로 모아 400 {@code INVALID_INPUT}의 {@code errors}로 내린다({@code items[0].shipDate}처럼 위치를 붙인다).
 *
 * <ul>
 *   <li>{@code name}: 문자열, 앞뒤 공백(유니코드 공백) 제거 후 1~{@value WatchLimits#NAME_MAX} 코드포인트.
 *   <li>{@code items}: 생략·{@code null}이면 빈 목록, 배열이면 0~{@value WatchLimits#ITEMS_PER_GROUP}개.
 *   <li>{@code regionCode}: 공백만이 아닌 문자열. 다듬지 않고 카탈로그와 정확 일치로 찾는다(I-3과 같다, 없으면 404).
 *   <li>{@code itemId}: JSON 정수, 양수({@code 101.0}·문자열은 거부).
 *   <li>{@code shipDate}: {@code YYYY-MM-DD} 문자열, 오늘(KST) ~ 오늘 + {@value WatchLimits#SHIP_DATE_MAX_DAYS_AHEAD}일.
 *   <li>{@code label}: 선택, 문자열 또는 {@code null}. 앞뒤 공백 제거 후 0~{@value WatchLimits#LABEL_MAX} 코드포인트, 빈 값은 {@code null}.
 *   <li>글자를 받는 칸({@code name}·{@code regionCode}·{@code label})의 NUL과 짝 없는 서로게이트(utf8mb4로 저장할 수 없다)는 거부한다.
 * </ul>
 */
final class WatchRequestParser {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private WatchRequestParser() {}

    /** WG-2. */
    static GroupCreate create(Map<String, Object> body, LocalDate today) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String name = name(body, errors);
        List<ItemDraft> items = new ArrayList<>();
        Object rawItems = body.get("items");
        if (rawItems != null) {
            if (!(rawItems instanceof List<?> list)) {
                errors.add(new FieldErrorDetail("items", "items는 배열이어야 합니다."));
            } else if (list.size() > WatchLimits.ITEMS_PER_GROUP) {
                errors.add(new FieldErrorDetail("items", "items는 " + WatchLimits.ITEMS_PER_GROUP + "개 이하여야 합니다."));
            } else {
                for (int i = 0; i < list.size(); i++) {
                    String prefix = "items[" + i + "].";
                    if (list.get(i) instanceof Map<?, ?> item) {
                        ItemDraft draft = item(cast(item), today, prefix, errors);
                        if (draft != null) {
                            items.add(draft);
                        }
                    } else {
                        errors.add(new FieldErrorDetail("items[" + i + "]", "항목은 객체여야 합니다."));
                    }
                }
            }
        }
        throwIfAny(errors);
        return new GroupCreate(name, items);
    }

    /** WG-4. 앞뒤 공백을 제거한 이름. */
    static String rename(Map<String, Object> body) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String name = name(body, errors);
        throwIfAny(errors);
        return name;
    }

    /** WG-6. */
    static ItemDraft item(Map<String, Object> body, LocalDate today) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        ItemDraft draft = item(body, today, "", errors);
        throwIfAny(errors);
        return draft;
    }

    /** WG-7. {@code shipDate}·{@code label}이 모두 없으면 400. */
    static ItemPatch patch(Map<String, Object> body, LocalDate today) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        boolean hasShipDate = body.containsKey("shipDate");
        boolean hasLabel = body.containsKey("label");
        if (!hasShipDate && !hasLabel) {
            throw new InvalidRequestException("shipDate", "shipDate 또는 label 중 하나 이상을 보내야 합니다.");
        }
        LocalDate shipDate = hasShipDate ? shipDate(body.get("shipDate"), today, "shipDate", errors) : null;
        String label = hasLabel ? label(body.get("label"), "label", errors) : null;
        throwIfAny(errors);
        return new ItemPatch(shipDate, hasLabel, label);
    }

    /** 실패하면 {@code errors}에 더하고 {@code null}. */
    private static ItemDraft item(
            Map<String, Object> body, LocalDate today, String prefix, List<FieldErrorDetail> errors) {
        int before = errors.size();
        String regionCode = null;
        Object rawRegion = body.get("regionCode");
        if (!(rawRegion instanceof String region) || region.isBlank()) {
            errors.add(new FieldErrorDetail(prefix + "regionCode", "regionCode는 필수 문자열입니다."));
        } else if (hasForbiddenCharacter(region)) {
            errors.add(new FieldErrorDetail(prefix + "regionCode", "regionCode에 허용되지 않는 문자가 있습니다."));
        } else {
            regionCode = region;
        }
        Long itemId = itemId(body.get("itemId"), prefix + "itemId", errors);
        LocalDate shipDate = shipDate(body.get("shipDate"), today, prefix + "shipDate", errors);
        String label = label(body.get("label"), prefix + "label", errors);
        if (errors.size() > before) {
            return null;
        }
        return new ItemDraft(regionCode, itemId, shipDate, label);
    }

    private static String name(Map<String, Object> body, List<FieldErrorDetail> errors) {
        if (!(body.get("name") instanceof String raw)) {
            errors.add(new FieldErrorDetail("name", "name은 필수 문자열입니다."));
            return null;
        }
        String name = raw.strip();
        int length = name.codePointCount(0, name.length());
        if (length < 1 || length > WatchLimits.NAME_MAX) {
            errors.add(new FieldErrorDetail("name", "name은 앞뒤 공백을 빼고 1~" + WatchLimits.NAME_MAX + "자여야 합니다."));
            return null;
        }
        if (hasForbiddenCharacter(name)) {
            errors.add(new FieldErrorDetail("name", "name에 허용되지 않는 문자가 있습니다."));
            return null;
        }
        return name;
    }

    private static Long itemId(Object raw, String field, List<FieldErrorDetail> errors) {
        long value;
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short) {
            value = ((Number) raw).longValue();
        } else if (raw instanceof BigInteger big && big.bitLength() < Long.SIZE) {
            value = big.longValue();
        } else {
            errors.add(new FieldErrorDetail(field, "itemId는 양의 정수여야 합니다."));
            return null;
        }
        if (value < 1) {
            errors.add(new FieldErrorDetail(field, "itemId는 양의 정수여야 합니다."));
            return null;
        }
        return value;
    }

    private static LocalDate shipDate(Object raw, LocalDate today, String field, List<FieldErrorDetail> errors) {
        if (!(raw instanceof String text) || text.isBlank()) {
            errors.add(new FieldErrorDetail(field, "shipDate는 필수입니다."));
            return null;
        }
        LocalDate date;
        try {
            date = LocalDate.parse(text, DATE);
        } catch (DateTimeParseException e) {
            errors.add(new FieldErrorDetail(field, "shipDate는 YYYY-MM-DD 형식의 날짜여야 합니다."));
            return null;
        }
        LocalDate last = today.plusDays(WatchLimits.SHIP_DATE_MAX_DAYS_AHEAD);
        if (date.isBefore(today) || date.isAfter(last)) {
            errors.add(new FieldErrorDetail(field, "shipDate는 " + today + "부터 " + last + "까지여야 합니다."));
            return null;
        }
        return date;
    }

    private static String label(Object raw, String field, List<FieldErrorDetail> errors) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text)) {
            errors.add(new FieldErrorDetail(field, "label은 문자열 또는 null이어야 합니다."));
            return null;
        }
        String label = text.strip();
        if (label.codePointCount(0, label.length()) > WatchLimits.LABEL_MAX) {
            errors.add(new FieldErrorDetail(field, "label은 앞뒤 공백을 빼고 " + WatchLimits.LABEL_MAX + "자 이하여야 합니다."));
            return null;
        }
        if (hasForbiddenCharacter(label)) {
            errors.add(new FieldErrorDetail(field, "label에 허용되지 않는 문자가 있습니다."));
            return null;
        }
        return label.isEmpty() ? null : label;
    }

    private static boolean hasForbiddenCharacter(String value) {
        return value.codePoints()
                .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static void throwIfAny(List<FieldErrorDetail> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
