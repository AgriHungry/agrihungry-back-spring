package com.agrihungry.global.validation;

import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.util.List;
import java.util.function.Supplier;

/**
 * 다섯 입력 파서에 똑같이 넣는 글자 입력 묶음과 결과 표현. 파서마다 규칙이 달라 기대값은 파서별 {@code *TextRulesTest}에 둔다.
 *
 * <p>{@code \\u000D} 같은 유니코드 이스케이프는 컴파일 전에 치환되므로 줄바꿈은 {@code \r}·{@code \n}으로 적는다.
 */
public final class TextInputs {

    public static final String NUL_INSIDE = "a\u0000b";
    public static final String NUL_ONLY = "\u0000";
    public static final String NUL_PADDED = " \u0000 ";
    public static final String HIGH_SURROGATE = "a\uD83C";
    public static final String LOW_SURROGATE = "\uDF45a";
    public static final String REVERSED_PAIR = "\uDF45\uD83C";
    public static final String SURROGATE_PAIR = "\uD83C\uDF45";
    public static final String CR = "a\rb";
    public static final String CRLF = "a\r\nb";
    public static final String MIXED_NEWLINES = "a\r\r\n\nb";
    public static final String EMPTY = "";
    public static final String ASCII_BLANK = "  \t ";
    public static final String NEWLINE_BLANK = "\r\n\r";
    public static final String IDEOGRAPHIC_SPACE = "\u3000";
    public static final String NO_BREAK_SPACES = "\u00A0\u2007\u202F";
    public static final String FILE_SEPARATOR = "\u001C";
    public static final String ZERO_WIDTH_SPACE = "\u200B";
    public static final String PADDED = "  a  ";
    public static final String IDEOGRAPHIC_PADDED = "\u3000a\u3000";
    public static final String NO_BREAK_PADDED = "\u00A0a\u00A0";
    public static final String NEWLINE_PADDED = "\r\na\r\n";
    public static final String NORMAL = "12월 출하";

    private TextInputs() {}

    /** 코드포인트 {@code count}개(UTF-16으로는 두 배 길이). */
    public static String emoji(int count) {
        return SURROGATE_PAIR.repeat(count);
    }

    /** 통과한 값(저장되는 값). */
    public record Accepted(Object value) {}

    /** 400 {@code INVALID_INPUT}의 오류 목록. */
    public record Rejected(ErrorCode code, List<FieldErrorDetail> errors) {}

    public static Object accepted(Object value) {
        return new Accepted(value);
    }

    public static Object rejected(String field, String message) {
        return new Rejected(ErrorCode.INVALID_INPUT, List.of(new FieldErrorDetail(field, message)));
    }

    public static Object outcome(Supplier<?> parse) {
        try {
            return new Accepted(parse.get());
        } catch (InvalidRequestException e) {
            return new Rejected(e.getErrorCode(), e.getErrors());
        }
    }
}
