package com.agrihungry.post.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.post.domain.PostCategory;
import com.agrihungry.post.domain.PostCreateCommand;
import com.agrihungry.post.domain.PostPatchCommand;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * P-4·P-5 요청 본문 검증·정규화. PATCH는 생략과 {@code null}을 구분해야 하므로 DTO 대신 JSON 객체(Map)를 직접 읽는다.
 *
 * <ul>
 *   <li>CR·CRLF는 LF로 바꾼 뒤 검증한다. 앞뒤 공백은 자르지 않고 그대로 저장한다(길이·공백만 있는 값 검사에만 반영).
 *   <li>길이는 유니코드 코드포인트 수(제목 100, 본문 5000)다. 공백만 있는 값, NUL, 짝 없는 서로게이트는 거부한다.
 *   <li>숫자 ID는 JSON 정수(양수, long 범위)만 받는다. {@code 1.0}·문자열·불리언은 거부한다.
 * </ul>
 */
final class PostRequestParser {

    static final int TITLE_MAX = 100;
    static final int CONTENT_MAX = 5000;
    static final int IMAGE_MAX = 5;

    private PostRequestParser() {}

    static PostCreateCommand create(Map<String, Object> body) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        PostCategory category = category(body, true, errors);
        String title = text(body, "title", TITLE_MAX, true, errors);
        String content = text(body, "content", CONTENT_MAX, true, errors);
        Long itemId = null;
        if (body.get("itemId") != null) {
            itemId = positiveId(body.get("itemId"), "itemId", errors);
        }
        List<Long> imageIds = List.of();
        if (body.get("imageIds") != null) {
            imageIds = imageIds(body.get("imageIds"), errors);
        }
        throwIfAny(errors);
        return new PostCreateCommand(category, title, content, itemId, imageIds);
    }

    static PostPatchCommand patch(Map<String, Object> body) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        PostCategory category = category(body, false, errors);
        String title = text(body, "title", TITLE_MAX, false, errors);
        String content = text(body, "content", CONTENT_MAX, false, errors);
        boolean itemIdPresent = body.containsKey("itemId");
        Long itemId = null;
        if (itemIdPresent && body.get("itemId") != null) {
            itemId = positiveId(body.get("itemId"), "itemId", errors);
        }
        List<Long> imageIds = null;
        if (body.containsKey("imageIds")) {
            imageIds = body.get("imageIds") == null
                    ? nullNotAllowed("imageIds", errors)
                    : imageIds(body.get("imageIds"), errors);
        }
        throwIfAny(errors);
        return new PostPatchCommand(category, title, content, itemIdPresent, itemId, imageIds);
    }

    /** 검색어: 줄바꿈 정규화 후 앞뒤 공백 제거, 비면 필터 없음. 길이 상한은 두지 않는다(요청 크기 제한에 따른다). */
    static String keyword(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = normalizeNewlines(raw).strip();
        return normalized.isEmpty() ? null : normalized;
    }

    static String normalizeNewlines(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static PostCategory category(Map<String, Object> body, boolean required, List<FieldErrorDetail> errors) {
        if (!body.containsKey("category")) {
            if (required) {
                errors.add(new FieldErrorDetail("category", "category는 필수입니다."));
            }
            return null;
        }
        Object value = body.get("category");
        if (value instanceof String s) {
            var parsed = PostCategory.parse(s);
            if (parsed.isPresent()) {
                return parsed.get();
            }
        }
        errors.add(new FieldErrorDetail("category", "category는 FREE, PEST, CROP 중 하나여야 합니다."));
        return null;
    }

    private static String text(
            Map<String, Object> body, String field, int max, boolean required, List<FieldErrorDetail> errors) {
        if (!body.containsKey(field)) {
            if (required) {
                errors.add(new FieldErrorDetail(field, field + "은(는) 필수입니다."));
            }
            return null;
        }
        if (!(body.get(field) instanceof String raw)) {
            errors.add(new FieldErrorDetail(field, field + "은(는) 문자열이어야 합니다."));
            return null;
        }
        String value = normalizeNewlines(raw);
        if (value.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp))) {
            errors.add(new FieldErrorDetail(field, field + "은(는) 비어 있을 수 없습니다."));
            return null;
        }
        if (value.codePoints()
                .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE))) {
            errors.add(new FieldErrorDetail(field, field + "에 허용되지 않는 문자가 있습니다."));
            return null;
        }
        if (value.codePointCount(0, value.length()) > max) {
            errors.add(new FieldErrorDetail(field, field + "은(는) " + max + "자 이하여야 합니다."));
            return null;
        }
        return value;
    }

    private static Long positiveId(Object value, String field, List<FieldErrorDetail> errors) {
        if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() > 0) {
            return ((Number) value).longValue();
        }
        errors.add(new FieldErrorDetail(field, field + "은(는) 양의 정수여야 합니다."));
        return null;
    }

    private static List<Long> imageIds(Object value, List<FieldErrorDetail> errors) {
        if (!(value instanceof List<?> list)) {
            errors.add(new FieldErrorDetail("imageIds", "imageIds는 배열이어야 합니다."));
            return List.of();
        }
        if (list.size() > IMAGE_MAX) {
            errors.add(new FieldErrorDetail("imageIds", "이미지는 최대 " + IMAGE_MAX + "장입니다."));
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Object element : list) {
            Long id = positiveId(element, "imageIds", errors);
            if (id == null) {
                return List.of();
            }
            if (!seen.add(id)) {
                errors.add(new FieldErrorDetail("imageIds", "imageIds에 중복이 있습니다."));
                return List.of();
            }
            ids.add(id);
        }
        return List.copyOf(ids);
    }

    private static List<Long> nullNotAllowed(String field, List<FieldErrorDetail> errors) {
        errors.add(new FieldErrorDetail(field, field + "은(는) null일 수 없습니다."));
        return null;
    }

    private static void throwIfAny(List<FieldErrorDetail> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
