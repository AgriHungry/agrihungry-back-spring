package com.agrihungry.challenge.domain;

import static com.agrihungry.global.validation.TextInputs.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 챌린지 입력의 글자 검사 결과 고정. */
class ChallengeInputPolicyTextRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final String DATE = "2026-12-10";

    @ParameterizedTest
    @MethodSource("titleCases")
    void title(String input, Object expected) {
        assertThat(outcome(() -> ChallengeInputPolicy.create(null, input, "설명", DATE, DATE, "1", TODAY)
                        .title()))
                .isEqualTo(expected);
    }

    static Stream<Arguments> titleCases() {
        Object blank = rejected("title", "title은(는) 비어 있을 수 없습니다.");
        Object forbidden = rejected("title", "title에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("title", "title은(는) 50자 이하여야 합니다.");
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
                Arguments.of(emoji(50), accepted(emoji(50))),
                Arguments.of(emoji(50 + 1), tooLong),
                Arguments.of("a".repeat(50 - 1) + "\r\n", accepted("a".repeat(50 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(50 - 1), accepted(" " + "a".repeat(50 - 1))),
                Arguments.of(" " + "a".repeat(50), tooLong),
                Arguments.of("a".repeat(50) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(50 + 1), blank));
    }

    @ParameterizedTest
    @MethodSource("descriptionCases")
    void description(String input, Object expected) {
        assertThat(outcome(() -> ChallengeInputPolicy.create(null, "제목", input, DATE, DATE, "1", TODAY)
                        .description()))
                .isEqualTo(expected);
    }

    static Stream<Arguments> descriptionCases() {
        Object blank = rejected("description", "description은(는) 비어 있을 수 없습니다.");
        Object forbidden = rejected("description", "description에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("description", "description은(는) 1000자 이하여야 합니다.");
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
                Arguments.of(emoji(1000), accepted(emoji(1000))),
                Arguments.of(emoji(1000 + 1), tooLong),
                Arguments.of("a".repeat(1000 - 1) + "\r\n", accepted("a".repeat(1000 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(1000 - 1), accepted(" " + "a".repeat(1000 - 1))),
                Arguments.of(" " + "a".repeat(1000), tooLong),
                Arguments.of("a".repeat(1000) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(1000 + 1), blank));
    }

    @ParameterizedTest
    @MethodSource("memoCases")
    void memo(String input, Object expected) {
        assertThat(outcome(() -> ChallengeInputPolicy.checkinMemo(input))).isEqualTo(expected);
        assertThat(outcome(() ->
                        ChallengeInputPolicy.checkinPatch(input, null, false).memo()))
                .isEqualTo(expected);
    }

    static Stream<Arguments> memoCases() {
        Object blank = accepted(null);
        Object forbidden = rejected("memo", "memo에 허용되지 않는 문자가 있습니다.");
        Object tooLong = rejected("memo", "memo은(는) 200자 이하여야 합니다.");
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
                Arguments.of(emoji(200), accepted(emoji(200))),
                Arguments.of(emoji(200 + 1), tooLong),
                Arguments.of("a".repeat(200 - 1) + "\r\n", accepted("a".repeat(200 - 1) + "\n")),
                Arguments.of(" " + "a".repeat(200 - 1), accepted(" " + "a".repeat(200 - 1))),
                Arguments.of(" " + "a".repeat(200), tooLong),
                Arguments.of("a".repeat(200) + NUL_ONLY, forbidden),
                Arguments.of(" ".repeat(200 + 1), blank));
    }
}
