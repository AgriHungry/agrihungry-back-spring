package com.agrihungry.comment.controller;

import static com.agrihungry.global.validation.TextInputs.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 댓글 파서의 글자 검사 결과 고정. */
class CommentRequestParserTextRulesTest {

    @ParameterizedTest
    @MethodSource("contentCases")
    void content(String input, Object expected) {
        Map<String, Object> body = Map.of("content", input);

        assertThat(outcome(() -> CommentRequestParser.create(body).content())).isEqualTo(expected);
    }

    static Stream<Arguments> contentCases() {
        Object blank = rejected("content", "댓글은 비어 있을 수 없습니다.");
        Object forbidden = rejected("content", "댓글에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("content", "댓글은 1~500자입니다.");
        return Stream.of(
                Arguments.of(NUL_INSIDE, forbidden),
                Arguments.of(NUL_ONLY, forbidden),
                Arguments.of(NUL_PADDED, forbidden),
                Arguments.of(HIGH_SURROGATE, forbidden),
                Arguments.of(LOW_SURROGATE, forbidden),
                Arguments.of(REVERSED_PAIR, forbidden),
                Arguments.of(SURROGATE_PAIR, accepted(SURROGATE_PAIR)),
                Arguments.of(CR, accepted("a\nb")),
                Arguments.of(CRLF, accepted("a\nb")),
                Arguments.of(MIXED_NEWLINES, accepted("a\n\n\nb")),
                Arguments.of(EMPTY, blank),
                Arguments.of(ASCII_BLANK, blank),
                Arguments.of(NEWLINE_BLANK, blank),
                Arguments.of(IDEOGRAPHIC_SPACE, blank),
                Arguments.of(NO_BREAK_SPACES, blank),
                Arguments.of(FILE_SEPARATOR, blank),
                Arguments.of(ZERO_WIDTH_SPACE, accepted(ZERO_WIDTH_SPACE)),
                Arguments.of(PADDED, accepted(PADDED)),
                Arguments.of(IDEOGRAPHIC_PADDED, accepted(IDEOGRAPHIC_PADDED)),
                Arguments.of(NO_BREAK_PADDED, accepted(NO_BREAK_PADDED)),
                Arguments.of(NEWLINE_PADDED, accepted("\na\n")),
                Arguments.of(NORMAL, accepted(NORMAL)),
                Arguments.of(emoji(500), accepted(emoji(500))),
                Arguments.of(emoji(500 + 1), tooLong),
                Arguments.of("a".repeat(500 - 1) + "\r\n", accepted("a".repeat(500 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(500 - 1), accepted(" " + "a".repeat(500 - 1))),
                Arguments.of(" " + "a".repeat(500), tooLong),
                Arguments.of("a".repeat(500) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(500 + 1), blank));
    }
}
