package com.agrihungry.watch.controller;

import static com.agrihungry.global.validation.TextInputs.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 지켜보기 파서의 글자 검사 결과 고정. */
class WatchRequestParserTextRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @ParameterizedTest
    @MethodSource("nameCases")
    void name(String input, Object expected) {
        assertThat(outcome(() -> WatchRequestParser.rename(Map.of("name", input))))
                .isEqualTo(expected);
    }

    static Stream<Arguments> nameCases() {
        Object empty = rejected("name", "name은 앞뒤 공백을 빼고 1~30자여야 합니다.");
        Object forbidden = rejected("name", "name에 허용되지 않는 문자가 있습니다.");
        Object tooLong = empty;
        return Stream.of(
                Arguments.of(NUL_INSIDE, forbidden),
                Arguments.of(NUL_ONLY, forbidden),
                Arguments.of(NUL_PADDED, forbidden),
                Arguments.of(HIGH_SURROGATE, forbidden),
                Arguments.of(LOW_SURROGATE, forbidden),
                Arguments.of(REVERSED_PAIR, forbidden),
                Arguments.of(SURROGATE_PAIR, accepted(SURROGATE_PAIR)),
                Arguments.of(CR, accepted("a\rb")),
                Arguments.of(CRLF, accepted("a\r\nb")),
                Arguments.of(MIXED_NEWLINES, accepted("a\r\r\n\nb")),
                Arguments.of(EMPTY, empty),
                Arguments.of(ASCII_BLANK, empty),
                Arguments.of(NEWLINE_BLANK, empty),
                Arguments.of(IDEOGRAPHIC_SPACE, empty),
                Arguments.of(NO_BREAK_SPACES, accepted(NO_BREAK_SPACES)),
                Arguments.of(FILE_SEPARATOR, empty),
                Arguments.of(ZERO_WIDTH_SPACE, accepted(ZERO_WIDTH_SPACE)),
                Arguments.of(PADDED, accepted("a")),
                Arguments.of(IDEOGRAPHIC_PADDED, accepted("a")),
                Arguments.of(NO_BREAK_PADDED, accepted(NO_BREAK_PADDED)),
                Arguments.of(NEWLINE_PADDED, accepted("a")),
                Arguments.of(NORMAL, accepted(NORMAL)),
                Arguments.of(emoji(30), accepted(emoji(30))),
                Arguments.of(emoji(30 + 1), tooLong),
                Arguments.of(" " + "a".repeat(30) + " ", accepted("a".repeat(30))),
                Arguments.of("a".repeat(30 - 1) + "\r\n", accepted("a".repeat(30 - 1))),
                Arguments.of("a".repeat(30) + NUL_ONLY, tooLong),
                Arguments.of(" ".repeat(30 + 1), empty));
    }

    @ParameterizedTest
    @MethodSource("labelCases")
    void label(String input, Object expected) {
        assertThat(outcome(() ->
                        WatchRequestParser.patch(Map.of("label", input), TODAY).label()))
                .isEqualTo(expected);
    }

    static Stream<Arguments> labelCases() {
        Object forbidden = rejected("label", "label에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("label", "label은 앞뒤 공백을 빼고 20자 이하여야 합니다.");
        return Stream.of(
                Arguments.of(NUL_INSIDE, forbidden),
                Arguments.of(NUL_ONLY, forbidden),
                Arguments.of(NUL_PADDED, forbidden),
                Arguments.of(HIGH_SURROGATE, forbidden),
                Arguments.of(LOW_SURROGATE, forbidden),
                Arguments.of(REVERSED_PAIR, forbidden),
                Arguments.of(SURROGATE_PAIR, accepted(SURROGATE_PAIR)),
                Arguments.of(CR, accepted("a\rb")),
                Arguments.of(CRLF, accepted("a\r\nb")),
                Arguments.of(MIXED_NEWLINES, accepted("a\r\r\n\nb")),
                Arguments.of(EMPTY, accepted(null)),
                Arguments.of(ASCII_BLANK, accepted(null)),
                Arguments.of(NEWLINE_BLANK, accepted(null)),
                Arguments.of(IDEOGRAPHIC_SPACE, accepted(null)),
                Arguments.of(NO_BREAK_SPACES, accepted(NO_BREAK_SPACES)),
                Arguments.of(FILE_SEPARATOR, accepted(null)),
                Arguments.of(ZERO_WIDTH_SPACE, accepted(ZERO_WIDTH_SPACE)),
                Arguments.of(PADDED, accepted("a")),
                Arguments.of(IDEOGRAPHIC_PADDED, accepted("a")),
                Arguments.of(NO_BREAK_PADDED, accepted(NO_BREAK_PADDED)),
                Arguments.of(NEWLINE_PADDED, accepted("a")),
                Arguments.of(NORMAL, accepted(NORMAL)),
                Arguments.of(emoji(20), accepted(emoji(20))),
                Arguments.of(emoji(20 + 1), tooLong),
                Arguments.of(" " + "a".repeat(20) + " ", accepted("a".repeat(20))),
                Arguments.of("a".repeat(20 - 1) + "\r\n", accepted("a".repeat(20 - 1))),
                Arguments.of("a".repeat(20) + NUL_ONLY, tooLong),
                Arguments.of(" ".repeat(20 + 1), accepted(null)));
    }

    @ParameterizedTest
    @MethodSource("regionCodeCases")
    void regionCode(String input, Object expected) {
        Map<String, Object> body = Map.of("regionCode", input, "itemId", 101, "shipDate", "2026-12-24");

        assertThat(outcome(() -> WatchRequestParser.item(body, TODAY).regionCode()))
                .isEqualTo(expected);
    }

    static Stream<Arguments> regionCodeCases() {
        Object empty = rejected("regionCode", "regionCode는 필수 문자열입니다.");
        Object forbidden = rejected("regionCode", "regionCode에 허용되지 않는 문자가 있습니다.");
        return Stream.of(
                Arguments.of(NUL_INSIDE, forbidden),
                Arguments.of(NUL_ONLY, forbidden),
                Arguments.of(NUL_PADDED, forbidden),
                Arguments.of(HIGH_SURROGATE, forbidden),
                Arguments.of(LOW_SURROGATE, forbidden),
                Arguments.of(REVERSED_PAIR, forbidden),
                Arguments.of(SURROGATE_PAIR, accepted(SURROGATE_PAIR)),
                Arguments.of(CR, accepted(CR)),
                Arguments.of(CRLF, accepted(CRLF)),
                Arguments.of(MIXED_NEWLINES, accepted(MIXED_NEWLINES)),
                Arguments.of(EMPTY, empty),
                Arguments.of(ASCII_BLANK, empty),
                Arguments.of(NEWLINE_BLANK, empty),
                Arguments.of(IDEOGRAPHIC_SPACE, empty),
                Arguments.of(NO_BREAK_SPACES, accepted(NO_BREAK_SPACES)),
                Arguments.of(FILE_SEPARATOR, empty),
                Arguments.of(ZERO_WIDTH_SPACE, accepted(ZERO_WIDTH_SPACE)),
                Arguments.of(PADDED, accepted(PADDED)),
                Arguments.of(IDEOGRAPHIC_PADDED, accepted(IDEOGRAPHIC_PADDED)),
                Arguments.of(NO_BREAK_PADDED, accepted(NO_BREAK_PADDED)),
                Arguments.of(NEWLINE_PADDED, accepted(NEWLINE_PADDED)),
                Arguments.of(NORMAL, accepted(NORMAL)),
                Arguments.of(emoji(5000), accepted(emoji(5000))));
    }
}
