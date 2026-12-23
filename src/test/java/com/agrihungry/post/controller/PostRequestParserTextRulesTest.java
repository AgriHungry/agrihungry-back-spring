package com.agrihungry.post.controller;

import static com.agrihungry.global.validation.TextInputs.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 게시글 파서의 글자 검사 결과 고정. */
class PostRequestParserTextRulesTest {

    @ParameterizedTest
    @MethodSource("titleCases")
    void title(String input, Object expected) {
        Map<String, Object> patch = Map.of("title", input);

        assertThat(outcome(() -> PostRequestParser.patch(patch).title())).isEqualTo(expected);
    }

    static Stream<Arguments> titleCases() {
        Object blank = rejected("title", "title은(는) 비어 있을 수 없습니다.");
        Object forbidden = rejected("title", "title에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("title", "title은(는) 100자 이하여야 합니다.");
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
                Arguments.of(emoji(100), accepted(emoji(100))),
                Arguments.of(emoji(100 + 1), tooLong),
                Arguments.of("a".repeat(100 - 1) + "\r\n", accepted("a".repeat(100 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(100 - 1), accepted(" " + "a".repeat(100 - 1))),
                Arguments.of(" " + "a".repeat(100), tooLong),
                Arguments.of("a".repeat(100) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(100 + 1), blank));
    }

    @ParameterizedTest
    @MethodSource("contentCases")
    void content(String input, Object expected) {
        Map<String, Object> patch = Map.of("content", input);

        assertThat(outcome(() -> PostRequestParser.patch(patch).content())).isEqualTo(expected);
    }

    static Stream<Arguments> contentCases() {
        Object blank = rejected("content", "content은(는) 비어 있을 수 없습니다.");
        Object forbidden = rejected("content", "content에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("content", "content은(는) 5000자 이하여야 합니다.");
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
                Arguments.of(emoji(5000), accepted(emoji(5000))),
                Arguments.of(emoji(5000 + 1), tooLong),
                Arguments.of("a".repeat(5000 - 1) + "\r\n", accepted("a".repeat(5000 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(5000 - 1), accepted(" " + "a".repeat(5000 - 1))),
                Arguments.of(" " + "a".repeat(5000), tooLong),
                Arguments.of("a".repeat(5000) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(5000 + 1), blank));
    }

    @ParameterizedTest
    @MethodSource("keywordCases")
    void keyword(String input, String expected) {
        assertThat(PostRequestParser.keyword(input)).isEqualTo(expected);
    }

    static Stream<Arguments> keywordCases() {
        return Stream.of(
                Arguments.of(NUL_INSIDE, NUL_INSIDE),
                Arguments.of(NUL_ONLY, NUL_ONLY),
                Arguments.of(NUL_PADDED, NUL_ONLY),
                Arguments.of(HIGH_SURROGATE, HIGH_SURROGATE),
                Arguments.of(LOW_SURROGATE, LOW_SURROGATE),
                Arguments.of(REVERSED_PAIR, REVERSED_PAIR),
                Arguments.of(SURROGATE_PAIR, SURROGATE_PAIR),
                Arguments.of(CR, "a\nb"),
                Arguments.of(CRLF, "a\nb"),
                Arguments.of(MIXED_NEWLINES, "a\n\n\nb"),
                Arguments.of(EMPTY, null),
                Arguments.of(ASCII_BLANK, null),
                Arguments.of(NEWLINE_BLANK, null),
                Arguments.of(IDEOGRAPHIC_SPACE, null),
                Arguments.of(NO_BREAK_SPACES, NO_BREAK_SPACES),
                Arguments.of(FILE_SEPARATOR, null),
                Arguments.of(ZERO_WIDTH_SPACE, ZERO_WIDTH_SPACE),
                Arguments.of(PADDED, "a"),
                Arguments.of(IDEOGRAPHIC_PADDED, "a"),
                Arguments.of(NO_BREAK_PADDED, NO_BREAK_PADDED),
                Arguments.of(NEWLINE_PADDED, "a"),
                Arguments.of(NORMAL, NORMAL),
                Arguments.of(emoji(5000 + 1), emoji(5000 + 1)));
    }
}
