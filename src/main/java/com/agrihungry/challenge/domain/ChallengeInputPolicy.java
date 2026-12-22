package com.agrihungry.challenge.domain;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * CH-1·CH-9·CH-10의 multipart 텍스트 필드 검증·정규화(35 API 명세 6-2). 길이는 유니코드 코드포인트 수이며 게시글과 같이 CR·CRLF를 LF로 바꾼 뒤 검증하고, 공백만 있는 값·NUL·짝 없는
 * 서로게이트는 거부한다. 앞뒤 공백은 자르지 않고 저장한다. 오류는 모두 400 {@code INVALID_INPUT}이다.
 */
public final class ChallengeInputPolicy {

    public static final int TITLE_MAX = 50;
    public static final int DESCRIPTION_MAX = 1000;
    public static final int MEMO_MAX = 200;
    public static final int PERIOD_MAX_DAYS = 366;

    /** 4자리 연도의 {@code yyyy-MM-dd}만 받는다({@code +10000-01-01}·{@code 2026-1-5}·존재하지 않는 날짜는 거부). */
    private static final Pattern DATE_SHAPE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,9}");

    private ChallengeInputPolicy() {}

    /**
     * CH-1 필드를 검증한다.
     *
     * @param today 오늘(KST). 시작일은 오늘 이후(오늘 포함)여야 한다(시작일 ≤ 종료일이므로 종료일도 같다)
     */
    public static ChallengeCreateCommand create(
            String type,
            String title,
            String description,
            String startDate,
            String endDate,
            String goalCount,
            LocalDate today) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        if (type != null
                && ChallengeType.parse(type)
                        .filter(t -> t == ChallengeType.CHECKIN)
                        .isEmpty()) {
            errors.add(new FieldErrorDetail("type", "type은 CHECKIN만 사용할 수 있습니다."));
        }
        String parsedTitle = required(title, "title", TITLE_MAX, errors);
        String parsedDescription = required(description, "description", DESCRIPTION_MAX, errors);
        LocalDate start = date(startDate, "startDate", errors);
        LocalDate end = date(endDate, "endDate", errors);
        Integer goal = goal(goalCount, errors);
        if (start != null && start.isBefore(today)) {
            errors.add(new FieldErrorDetail("startDate", "startDate는 오늘 이후여야 합니다."));
        }
        if (start != null && end != null) {
            if (start.isAfter(end)) {
                errors.add(new FieldErrorDetail("endDate", "endDate는 startDate와 같거나 이후여야 합니다."));
            } else {
                long days = ChronoUnit.DAYS.between(start, end) + 1;
                if (days > PERIOD_MAX_DAYS) {
                    errors.add(new FieldErrorDetail("endDate", "기간은 최대 " + PERIOD_MAX_DAYS + "일입니다."));
                } else if (goal != null && goal > days) {
                    errors.add(new FieldErrorDetail("goalCount", "goalCount는 기간의 날 수(" + days + ") 이하여야 합니다."));
                }
            }
        }
        throwIfAny(errors);
        return new ChallengeCreateCommand(parsedTitle, parsedDescription, start, end, goal);
    }

    /**
     * CH-9의 메모. 없거나 공백만이면 {@code null}(저장하지 않음)이다.
     *
     * @throws InvalidRequestException 200자 초과, 허용하지 않는 문자
     */
    public static String checkinMemo(String memo) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String value = memo(memo, errors);
        throwIfAny(errors);
        return value;
    }

    /**
     * CH-10 필드를 검증한다.
     *
     * @param removeImage {@code "true"}·{@code "false"}(대소문자 무시)만 받는다. 없으면 {@code false}
     * @param hasImage 새 사진이 함께 왔는지. {@code removeImage=true}와 함께 올 수 없다
     */
    public static CheckinPatchCommand checkinPatch(String memo, String removeImage, boolean hasImage) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String value = memo == null ? null : memo(memo, errors);
        boolean remove = false;
        if (removeImage != null) {
            if ("true".equalsIgnoreCase(removeImage)) {
                remove = true;
            } else if (!"false".equalsIgnoreCase(removeImage)) {
                errors.add(new FieldErrorDetail("removeImage", "removeImage는 true 또는 false여야 합니다."));
            }
        }
        if (remove && hasImage) {
            errors.add(new FieldErrorDetail("removeImage", "image와 removeImage=true는 함께 보낼 수 없습니다."));
        }
        throwIfAny(errors);
        return new CheckinPatchCommand(memo != null, value, remove);
    }

    public static String normalizeNewlines(String value) {
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String required(String raw, String field, int max, List<FieldErrorDetail> errors) {
        if (raw == null) {
            errors.add(new FieldErrorDetail(field, field + "은(는) 필수입니다."));
            return null;
        }
        String value = normalizeNewlines(raw);
        if (isBlank(value)) {
            errors.add(new FieldErrorDetail(field, field + "은(는) 비어 있을 수 없습니다."));
            return null;
        }
        return checked(value, field, max, errors);
    }

    /** 메모: 공백만이면 {@code null}. */
    private static String memo(String raw, List<FieldErrorDetail> errors) {
        if (raw == null) {
            return null;
        }
        String value = normalizeNewlines(raw);
        if (isBlank(value)) {
            return null;
        }
        return checked(value, "memo", MEMO_MAX, errors);
    }

    private static String checked(String value, String field, int max, List<FieldErrorDetail> errors) {
        if (value.codePoints()
                .anyMatch(cp -> cp == 0 || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE))) {
            errors.add(new FieldErrorDetail(field, field + "에 허용되지 않는 문자가 있습니다."));
            return null;
        }
        if (value.codePointCount(0, value.length()) > max) {
            errors.add(new FieldErrorDetail(field, field + "은(는) " + max + "자 이하여야 합니다."));
            return null;
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }

    private static LocalDate date(String raw, String field, List<FieldErrorDetail> errors) {
        if (raw == null) {
            errors.add(new FieldErrorDetail(field, field + "은(는) 필수입니다."));
            return null;
        }
        try {
            if (!DATE_SHAPE.matcher(raw).matches()) {
                throw new DateTimeParseException("not yyyy-MM-dd", raw, 0);
            }
            return LocalDate.parse(raw, DATE_FORMAT);
        } catch (DateTimeParseException e) {
            errors.add(new FieldErrorDetail(field, field + "은(는) yyyy-MM-dd 형식의 날짜여야 합니다."));
            return null;
        }
    }

    private static Integer goal(String raw, List<FieldErrorDetail> errors) {
        if (raw == null) {
            errors.add(new FieldErrorDetail("goalCount", "goalCount는 필수입니다."));
            return null;
        }
        if (!DIGITS.matcher(raw).matches() || Integer.parseInt(raw) < 1) {
            errors.add(new FieldErrorDetail("goalCount", "goalCount는 1 이상의 정수여야 합니다."));
            return null;
        }
        return Integer.parseInt(raw);
    }

    private static void throwIfAny(List<FieldErrorDetail> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
    }
}
