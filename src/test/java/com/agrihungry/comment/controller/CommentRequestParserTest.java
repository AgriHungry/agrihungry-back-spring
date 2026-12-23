package com.agrihungry.comment.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CommentRequestParserTest {

    @Test
    @DisplayName("CR·CRLF를 LF로 바꾼 뒤 코드포인트로 길이를 세고 앞뒤 공백은 그대로 둔다")
    void normalizesAndCountsCodePoints() {
        String emoji = "👍🏽"; // 코드포인트 2개, UTF-16 4개
        String content = " " + emoji.repeat(249) + "\r\n"; // 1 + 498 + LF 1 = 500
        var parsed = CommentRequestParser.create(Map.of("content", content));
        assertThat(parsed.content()).isEqualTo(" " + emoji.repeat(249) + "\n");
        assertThat(parsed.mentionMemberIds()).isEmpty();

        assertThatThrownBy(() -> CommentRequestParser.create(Map.of("content", content + "x")))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(CommentRequestParser.create(Map.of("content", "a\rb")).content())
                .isEqualTo("a\nb");
    }

    @Test
    @DisplayName("공백만 있는 값(전각 공백·줄바꿈 포함)·NUL·짝 없는 서로게이트·문자열 아닌 값은 거부한다")
    void rejectsBlankAndInvalidCharacters() {
        for (Object bad : List.of("", "\r\n", " 　\t ", "a\u0000", "\ud83d", 5, List.of("x"))) {
            assertThatThrownBy(() -> CommentRequestParser.create(Map.of("content", bad)))
                    .as("content=%s", bad)
                    .isInstanceOf(InvalidRequestException.class);
        }
        Map<String, Object> nullContent = new HashMap<>();
        nullContent.put("content", null);
        assertThatThrownBy(() -> CommentRequestParser.create(nullContent)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> CommentRequestParser.create(Map.of())).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("언급 ID는 중복을 한 번만 남기고 처음 나온 순서를 유지한다. null·생략은 빈 목록이다")
    void deduplicatesMentionsPreservingOrder() {
        var parsed = CommentRequestParser.create(Map.of("content", "x", "mentionMemberIds", List.of(3, 1, 3, 2L, 1)));
        assertThat(parsed.mentionMemberIds()).containsExactly(3L, 1L, 2L);

        Map<String, Object> nullMentions = new HashMap<>();
        nullMentions.put("content", "x");
        nullMentions.put("mentionMemberIds", null);
        assertThat(CommentRequestParser.create(nullMentions).mentionMemberIds()).isEmpty();
    }

    @Test
    @DisplayName("언급은 중복을 뺀 회원 10명까지다. 11명부터는 mentionMemberIds 오류다")
    void limitsDistinctMentions() {
        List<Long> ten = LongStream.rangeClosed(1, 10).boxed().toList();
        assertThat(CommentRequestParser.create(Map.of("content", "x", "mentionMemberIds", ten))
                        .mentionMemberIds())
                .isEqualTo(ten);

        List<Long> repeated = new ArrayList<>(ten);
        repeated.add(1L); // 11개지만 서로 다른 회원은 10명
        assertThat(CommentRequestParser.create(Map.of("content", "x", "mentionMemberIds", repeated))
                        .mentionMemberIds())
                .isEqualTo(ten);

        List<Long> eleven = LongStream.rangeClosed(1, 11).boxed().toList();
        assertThatThrownBy(() -> CommentRequestParser.create(Map.of("content", "x", "mentionMemberIds", eleven)))
                .isInstanceOfSatisfying(
                        InvalidRequestException.class,
                        e -> assertThat(e.getErrors())
                                .extracting(FieldErrorDetail::field)
                                .containsExactly("mentionMemberIds"));
    }

    @Test
    @DisplayName("언급 ID는 양의 JSON 정수 배열만 받는다")
    void rejectsInvalidMentionIds() {
        for (Object bad : List.of(
                5, "1", List.of(0), List.of(-1), List.of(1.5), List.of("1"), List.of(true), Arrays.asList(1, null))) {
            assertThatThrownBy(() -> CommentRequestParser.create(Map.of("content", "x", "mentionMemberIds", bad)))
                    .as("mentionMemberIds=%s", bad)
                    .isInstanceOf(InvalidRequestException.class);
        }
    }
}
