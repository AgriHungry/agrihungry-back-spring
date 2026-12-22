package com.agrihungry.member.domain;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** 이메일 가입 입력 규칙(W07). 컨트롤러 검증과 서비스 정규화가 같은 규칙을 쓰도록 한곳에 둔다. */
public final class MemberInputPolicy {

    public static final int EMAIL_MAX_LENGTH = 255;

    /** 한글 완성형(U+AC00~U+D7A3)·영문·숫자 2~12자. 공백·자모·특수문자는 불가. 앞뒤 공백도 제거하지 않는다. */
    public static final String NICKNAME_REGEX = "[가-힣A-Za-z0-9]{2,12}";

    public static final String NICKNAME_MESSAGE = "닉네임은 한글·영문·숫자 2~12자여야 합니다.";

    public static final int PASSWORD_MIN_CODE_POINTS = 10;

    /** bcrypt는 72바이트를 넘는 입력을 처리하지 못한다. 인코딩 전에 거부한다. */
    public static final int PASSWORD_MAX_BYTES = 72;

    private static final String ATEXT = "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+";
    private static final String LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?";
    private static final Pattern EMAIL =
            Pattern.compile(ATEXT + "(?:\\." + ATEXT + ")*@" + LABEL + "(?:\\." + LABEL + ")+");

    private MemberInputPolicy() {}

    /** 앞뒤 공백 제거 + 소문자(Locale.ROOT). 저장·중복 확인 모두 이 값을 쓴다. */
    public static String normalizeEmail(String raw) {
        return raw == null ? null : raw.trim().toLowerCase(Locale.ROOT);
    }

    /** 정규화한 값이 비어 있지 않고, 이메일 형태이며, 255자 이하인지 확인한다. */
    public static boolean isValidEmail(String raw) {
        String email = normalizeEmail(raw);
        return email != null
                && !email.isEmpty()
                && email.length() <= EMAIL_MAX_LENGTH
                && EMAIL.matcher(email).matches();
    }

    /** 공백 제거 없이 유니코드 코드포인트 10개 이상, UTF-8 72바이트 이하. 문자 종류는 강제하지 않는다. */
    public static boolean isValidPassword(String password) {
        return password != null
                && password.codePointCount(0, password.length()) >= PASSWORD_MIN_CODE_POINTS
                && password.getBytes(StandardCharsets.UTF_8).length <= PASSWORD_MAX_BYTES;
    }
}
