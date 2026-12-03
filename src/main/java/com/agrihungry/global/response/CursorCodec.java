package com.agrihungry.global.response;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/**
 * 커서를 불투명 문자열로 인코딩·디코딩한다. (35 API 명세 v2 §0)
 *
 * <p>커서에는 목록 종류({@code listType})와 조회 대상({@code scope}, 예: 팔로워 목록의 회원 ID)을 함께 담는다. 다른 목록이나 다른 대상의
 * 커서, 형식이 잘못된 커서는 400 {@code INVALID_CURSOR}로 거부한다. 클라이언트는 내부 구조에 의존하지 않는다.
 */
public final class CursorCodec {

    private static final String VERSION = "v1";
    private static final String SEPARATOR = "|";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private CursorCodec() {}

    public static String encode(String listType, String scope, Cursor cursor) {
        Objects.requireNonNull(listType, "listType");
        Objects.requireNonNull(cursor, "cursor");
        String raw = String.join(
                SEPARATOR,
                VERSION,
                listType,
                scope == null ? "" : scope,
                Long.toString(cursor.createdAt().getEpochSecond()),
                Integer.toString(cursor.createdAt().getNano()),
                Long.toString(cursor.id()));
        return ENCODER.encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @return 첫 페이지 요청이면 {@code null}
     * @throws BusinessException {@code INVALID_CURSOR} 형식 오류 또는 목록 종류·대상 불일치
     */
    public static Cursor decode(String token, String listType, String scope) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts;
        try {
            parts = new String(DECODER.decode(token), StandardCharsets.UTF_8).split("\\|", -1);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        if (parts.length != 6 || !VERSION.equals(parts[0])) {
            throw invalid();
        }
        String expectedScope = scope == null ? "" : scope;
        if (!parts[1].equals(listType) || !parts[2].equals(expectedScope)) {
            throw invalid();
        }
        try {
            Instant createdAt = Instant.ofEpochSecond(Long.parseLong(parts[3]), Integer.parseInt(parts[4]));
            long id = Long.parseLong(parts[5]);
            if (id <= 0) {
                throw invalid();
            }
            return new Cursor(createdAt, id);
        } catch (NumberFormatException | ArithmeticException | DateTimeException e) {
            throw invalid();
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.INVALID_CURSOR);
    }
}
