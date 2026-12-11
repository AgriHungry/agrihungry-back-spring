package com.agrihungry.price.load;

import static com.agrihungry.price.load.PriceLoadException.require;

import com.agrihungry.price.load.mapper.PriceWriteMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 입력 파일 읽기와 두 형식이 같이 쓰는 검사. 실패 메시지에 입력 내용을 옮기지 않는다. */
final class PriceLoadInputs {

    /** 소수는 이진 부동소수를 거치지 않고 파일의 십진 표기 그대로 읽는다(W5). */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private static final Pattern DATE = Pattern.compile("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}");
    /** 연도는 1000~9999로 {@link #date}·DB {@code DATETIME}과 같다. */
    private static final Pattern GENERATED_AT =
            Pattern.compile("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?");

    private static final Pattern REGION_CODE = Pattern.compile("[0-9]{2,4}");
    private static final Pattern ITEM_CODE = Pattern.compile("[0-9A-Za-z]{1,10}");

    private PriceLoadInputs() {}

    static byte[] read(Path file, String missingCode) {
        require(Files.isRegularFile(file), missingCode);
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new PriceLoadException(missingCode);
        }
    }

    static String utf8(byte[] bytes, String code) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new PriceLoadException(code);
        }
    }

    static JsonNode json(byte[] bytes, String code) {
        try {
            JsonNode node = JSON.readTree(utf8(bytes, code));
            require(node != null && node.isObject(), code);
            return node;
        } catch (JacksonException e) {
            throw new PriceLoadException(code);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 문자열 필드. 없거나 문자열이 아니면 {@code null}. */
    static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    static LocalDate date(String raw, String code, String location) {
        require(raw != null && DATE.matcher(raw).matches(), code, location);
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new PriceLoadException(code, location);
        }
    }

    /** KST 벽시계 시각. offset 없음, 소수 초는 1~6자리(DB {@code DATETIME(6)}). */
    static LocalDateTime generatedAt(String raw) {
        require(raw != null && GENERATED_AT.matcher(raw).matches(), "INVALID_GENERATED_AT");
        try {
            return LocalDateTime.parse(raw);
        } catch (DateTimeParseException e) {
            throw new PriceLoadException("INVALID_GENERATED_AT");
        }
    }

    /** 카탈로그 식별자(지역 + 품목·품종·등급 코드 + 단위). 검사를 통과한 코드만 이후 오류 위치에 옮긴다. */
    static SeriesId series(
            String region,
            String category,
            String product,
            String variety,
            String grade,
            String unit,
            String location) {
        require(region != null && REGION_CODE.matcher(region).matches(), "INVALID_REGION_CODE", location);
        for (String code : new String[] {category, product, variety, grade}) {
            require(code != null && ITEM_CODE.matcher(code).matches(), "INVALID_ITEM_CODE", location);
        }
        require(isLabel(unit, 20), "INVALID_UNIT", location);
        return new SeriesId(region, category, product, variety, grade, unit);
    }

    /** 컬럼에 자르거나 다듬지 않고 넣을 수 있는 비어 있지 않은 문자열. */
    static boolean isLabel(String value, int maxLength) {
        return value != null
                && !value.isEmpty()
                && value.equals(value.strip())
                && value.codePointCount(0, value.length()) <= maxLength
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    record SeriesId(String region, String category, String product, String variety, String grade, String unit)
            implements PriceWriteMapper.ItemKey {

        /** 오류 위치. 단위는 자유 문자열이라 옮기지 않는다. */
        String location() {
            return "region=" + region + " item=" + category + "/" + product + "/" + variety + "/" + grade;
        }

        String sortKey() {
            return String.join("|", region, category, product, variety, grade, unit);
        }
    }
}
