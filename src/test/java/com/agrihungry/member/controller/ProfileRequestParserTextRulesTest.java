package com.agrihungry.member.controller;

import static com.agrihungry.global.validation.TextInputs.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 프로필 파서의 글자 검사 결과 고정. */
class ProfileRequestParserTextRulesTest {

    @ParameterizedTest
    @MethodSource("bioCases")
    void bio(String input, Object expected) {
        Map<String, Object> body = Map.of("bio", input);

        assertThat(outcome(() -> ProfileRequestParser.patch(body).bio())).isEqualTo(expected);
    }

    static Stream<Arguments> bioCases() {
        Object forbidden = rejected("bio", "bio에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("bio", "bio는 255자 이하여야 합니다.");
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
                Arguments.of(EMPTY, accepted(EMPTY)),
                Arguments.of(ASCII_BLANK, accepted(ASCII_BLANK)),
                Arguments.of(NEWLINE_BLANK, accepted(NEWLINE_BLANK)),
                Arguments.of(IDEOGRAPHIC_SPACE, accepted(IDEOGRAPHIC_SPACE)),
                Arguments.of(NO_BREAK_SPACES, accepted(NO_BREAK_SPACES)),
                Arguments.of(FILE_SEPARATOR, accepted(FILE_SEPARATOR)),
                Arguments.of(ZERO_WIDTH_SPACE, accepted(ZERO_WIDTH_SPACE)),
                Arguments.of(PADDED, accepted(PADDED)),
                Arguments.of(IDEOGRAPHIC_PADDED, accepted(IDEOGRAPHIC_PADDED)),
                Arguments.of(NO_BREAK_PADDED, accepted(NO_BREAK_PADDED)),
                Arguments.of(NEWLINE_PADDED, accepted(NEWLINE_PADDED)),
                Arguments.of(NORMAL, accepted(NORMAL)),
                Arguments.of(emoji(255), accepted(emoji(255))),
                Arguments.of(emoji(255 + 1), tooLong),
                Arguments.of("a".repeat(254) + "\r\n", tooLong),
                Arguments.of(" ".repeat(255), accepted(" ".repeat(255))),
                Arguments.of(" ".repeat(256), tooLong),
                Arguments.of("a".repeat(255) + NUL_ONLY, forbidden));
    }
}
