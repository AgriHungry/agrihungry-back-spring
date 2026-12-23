package com.agrihungry.global.validation;

/**
 * 입력 파서들이 똑같이 쓰는 글자 규칙. 오류 필드·메시지, 검사 순서, 앞뒤 공백 처리, 길이 상한은 파서마다 달라 호출하는 쪽에 둔다.
 */
public final class TextRules {

    private TextRules() {}

    /** CR·CRLF를 LF로 바꾼다. */
    public static String normalizeNewlines(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * 비었거나 유니코드 공백·구분자뿐이면 {@code true}. 줄바꿈 없는 공백(U+00A0 등)도 공백으로 본다는 점이 {@link String#isBlank()}와 다르다.
     */
    public static boolean isBlank(String value) {
        return value.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }

    /** NUL이나 짝 없는 서로게이트(utf8mb4로 저장할 수 없다)가 있으면 {@code true}. */
    public static boolean hasForbiddenCharacter(String value) {
        return value.codePoints()
                .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE));
    }
}
