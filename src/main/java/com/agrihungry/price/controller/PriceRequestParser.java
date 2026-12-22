package com.agrihungry.price.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * I-1~I-4 쿼리 파라미터 검증. 오류는 필드마다 모아 400 {@code INVALID_INPUT}의 {@code errors}로 한 번에 돌려준다(누락 field가 남도록 수동 검증).
 *
 * <ul>
 *   <li>{@code region}: 필수, 공백만 있는 값은 누락과 같다. 값은 다듬지 않고 그대로 카탈로그와 정확 일치로 찾는다(없으면 404).
 *   <li>{@code itemId}: 양의 정수(10진 숫자만, 부호·공백·소수점 없음).
 *   <li>{@code from}·{@code to}: {@code YYYY-MM-DD} 실제 달력 날짜. 양끝 포함, {@code from ≤ to}. I-3은 필수, I-4는 함께 지정하거나 함께 생략(빈 값은 생략과 같다).
 *   <li>기간 길이: {@code to ≤ from + 4년}. API v2의 "과거 보관 범위 4년 이내 기준안"을 <b>요청 기간 길이</b>로 해석한 BE 제안이다(시작일이 오늘 기준
 *       4년 안이어야 한다는 해석은 적용하지 않음).
 * </ul>
 */
final class PriceRequestParser {

    static final int MAX_RANGE_YEARS = 4;

    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private PriceRequestParser() {}

    record SeriesQuery(String region, long itemId, LocalDate from, LocalDate to) {}

    /** {@code from}·{@code to}는 둘 다 값이 있거나 둘 다 {@code null}. */
    record PredictionQuery(String region, long itemId, LocalDate from, LocalDate to) {}

    static String region(String region) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String value = requireRegion(region, errors);
        throwIfAny(errors);
        return value;
    }

    static SeriesQuery series(String itemId, String region, String from, String to) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        Long item = itemId(itemId, errors);
        String regionCode = requireRegion(region, errors);
        LocalDate start = date("from", from, errors);
        LocalDate end = date("to", to, errors);
        checkRange(start, end, errors);
        throwIfAny(errors);
        return new SeriesQuery(regionCode, item, start, end);
    }

    static PredictionQuery predictions(String itemId, String region, String from, String to) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        Long item = itemId(itemId, errors);
        String regionCode = requireRegion(region, errors);
        LocalDate start = null;
        LocalDate end = null;
        // 한쪽만 있으면 없는 쪽이 "필수" 오류가 된다.
        if (!isAbsent(from) || !isAbsent(to)) {
            start = date("from", from, errors);
            end = date("to", to, errors);
            checkRange(start, end, errors);
        }
        throwIfAny(errors);
        return new PredictionQuery(regionCode, item, start, end);
    }

    private static boolean isAbsent(String raw) {
        return raw == null || raw.isBlank();
    }

    private static void checkRange(LocalDate start, LocalDate end, List<FieldErrorDetail> errors) {
        if (start != null && end != null) {
            if (start.isAfter(end)) {
                errors.add(new FieldErrorDetail("from", "from은 to보다 늦을 수 없습니다."));
            } else if (end.isAfter(start.plusYears(MAX_RANGE_YEARS))) {
                errors.add(new FieldErrorDetail("to", "조회 기간은 최대 " + MAX_RANGE_YEARS + "년입니다."));
            }
        }
    }

    private static String requireRegion(String region, List<FieldErrorDetail> errors) {
        if (region == null || region.isBlank()) {
            errors.add(new FieldErrorDetail("region", "region은 필수입니다."));
            return null;
        }
        return region;
    }

    private static Long itemId(String raw, List<FieldErrorDetail> errors) {
        if (raw == null || raw.isBlank()) {
            errors.add(new FieldErrorDetail("itemId", "itemId는 필수입니다."));
            return null;
        }
        if (!POSITIVE_INTEGER.matcher(raw).matches()) {
            errors.add(new FieldErrorDetail("itemId", "itemId는 양의 정수여야 합니다."));
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            errors.add(new FieldErrorDetail("itemId", "itemId는 양의 정수여야 합니다."));
            return null;
        }
    }

    private static LocalDate date(String field, String raw, List<FieldErrorDetail> errors) {
        if (raw == null || raw.isBlank()) {
            errors.add(new FieldErrorDetail(field, field + "는 필수입니다."));
            return null;
        }
        try {
            return LocalDate.parse(raw, DATE);
        } catch (DateTimeParseException e) {
            errors.add(new FieldErrorDetail(field, field + "는 YYYY-MM-DD 형식의 날짜여야 합니다."));
            return null;
        }
    }

    private static void throwIfAny(List<FieldErrorDetail> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
