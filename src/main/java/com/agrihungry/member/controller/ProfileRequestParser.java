package com.agrihungry.member.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.service.ProfileService.ProfileUpdate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * M-2 본문 검증. 생략과 {@code null}을 구분해야 하므로 JSON 객체(Map)를 직접 읽는다. 알 수 없는 키는 무시한다.
 *
 * <ul>
 *   <li>{@code nickname}: 가입과 같은 규칙({@link MemberInputPolicy#NICKNAME_REGEX}). {@code null}은 거부한다(닉네임은 필수 값).
 *   <li>{@code bio}: 15 D13 결정(2026-12-02, 결정완료·변경 가능). 최대 255 유니코드 코드포인트(저장 컬럼 {@code VARCHAR(255)}와 같다)이고 NUL과 짝 없는
 *       서로게이트는 거부한다. 명시적 {@code null}은 지우기, 필드 생략은 유지다. 그 밖의 정규화·공백 처리는 하지 않는다.
 * </ul>
 */
final class ProfileRequestParser {

    /** D13의 최대 길이(코드포인트). 저장 컬럼 상한과 같다. */
    static final int BIO_STORAGE_MAX = 255;

    private static final Pattern NICKNAME = Pattern.compile(MemberInputPolicy.NICKNAME_REGEX);

    private ProfileRequestParser() {}

    static ProfileUpdate patch(Map<String, Object> body) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String nickname = null;
        if (body.containsKey("nickname")) {
            if (body.get("nickname") instanceof String raw
                    && NICKNAME.matcher(raw).matches()) {
                nickname = raw;
            } else {
                errors.add(new FieldErrorDetail("nickname", MemberInputPolicy.NICKNAME_MESSAGE));
            }
        }
        boolean bioPresent = body.containsKey("bio");
        String bio = null;
        if (bioPresent && body.get("bio") != null) {
            if (!(body.get("bio") instanceof String raw)) {
                errors.add(new FieldErrorDetail("bio", "bio는 문자열 또는 null이어야 합니다."));
            } else if (raw.codePoints()
                    .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE))) {
                errors.add(new FieldErrorDetail("bio", "bio에 허용되지 않는 문자가 있습니다."));
            } else if (raw.codePointCount(0, raw.length()) > BIO_STORAGE_MAX) {
                errors.add(new FieldErrorDetail("bio", "bio는 " + BIO_STORAGE_MAX + "자 이하여야 합니다."));
            } else {
                bio = raw;
            }
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return new ProfileUpdate(nickname, bioPresent, bio);
    }
}
