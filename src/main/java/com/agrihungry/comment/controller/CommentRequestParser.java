package com.agrihungry.comment.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R-2 요청 본문 {@code {content, mentionMemberIds?}} 검증·정규화. 게시글(W16)과 같은 D09 규칙을 쓴다.
 *
 * <ul>
 *   <li>{@code content}: CR·CRLF → LF로 바꾼 뒤 1~500 코드포인트. 앞뒤 공백은 그대로 저장한다. 공백만 있는 값·NUL·짝 없는 서로게이트는 400.
 *   <li>{@code mentionMemberIds}: 생략·{@code null}은 언급 없음. 양의 JSON 정수 배열이며 중복은 한 번만 처리하고 처음 나온 순서를 유지한다. 중복을 뺀 회원은 최대 10명이며 넘으면 400.
 * </ul>
 */
final class CommentRequestParser {

    static final int CONTENT_MAX = 500;
    static final int MENTION_MAX = 10;

    private CommentRequestParser() {}

    record CreateComment(String content, List<Long> mentionMemberIds) {}

    static CreateComment create(Map<String, Object> body) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String content = content(body, errors);
        List<Long> mentions = mentions(body.get("mentionMemberIds"), errors);
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return new CreateComment(content, mentions);
    }

    static String normalizeNewlines(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String content(Map<String, Object> body, List<FieldErrorDetail> errors) {
        if (!body.containsKey("content") || body.get("content") == null) {
            errors.add(new FieldErrorDetail("content", "content는 필수입니다."));
            return null;
        }
        if (!(body.get("content") instanceof String raw)) {
            errors.add(new FieldErrorDetail("content", "content는 문자열이어야 합니다."));
            return null;
        }
        String value = normalizeNewlines(raw);
        if (value.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp))) {
            errors.add(new FieldErrorDetail("content", "댓글은 비어 있을 수 없습니다."));
            return null;
        }
        if (value.codePoints()
                .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE))) {
            errors.add(new FieldErrorDetail("content", "댓글에 허용되지 않는 문자가 있습니다."));
            return null;
        }
        if (value.codePointCount(0, value.length()) > CONTENT_MAX) {
            errors.add(new FieldErrorDetail("content", "댓글은 1~" + CONTENT_MAX + "자입니다."));
            return null;
        }
        return value;
    }

    private static List<Long> mentions(Object value, List<FieldErrorDetail> errors) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            errors.add(new FieldErrorDetail("mentionMemberIds", "mentionMemberIds는 배열이어야 합니다."));
            return List.of();
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (Object element : list) {
            if ((element instanceof Integer || element instanceof Long) && ((Number) element).longValue() > 0) {
                ids.add(((Number) element).longValue());
                if (ids.size() > MENTION_MAX) {
                    errors.add(
                            new FieldErrorDetail("mentionMemberIds", "mentionMemberIds는 최대 " + MENTION_MAX + "개입니다."));
                    return List.of();
                }
            } else {
                errors.add(new FieldErrorDetail("mentionMemberIds", "mentionMemberIds는 양의 정수 배열이어야 합니다."));
                return List.of();
            }
        }
        return List.copyOf(ids);
    }
}
