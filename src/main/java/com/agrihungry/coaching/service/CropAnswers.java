package com.agrihungry.coaching.service;

import com.agrihungry.ai.AiFinishReason;
import com.agrihungry.ai.AiResponseFormat;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.coaching.dto.CropCoachingResponse.Category;
import com.agrihungry.coaching.dto.CropCoachingResponse.ChecklistItem;
import com.agrihungry.coaching.dto.CropCoachingResponse.Confidence;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI-2의 두 JSON 응답 형식과 서버 검증. 스키마를 지정해 요청해도 받은 값을 다시 확인한다. 거부 사유는 코드값만 돌려준다(모델의 글을 담지 않는다).
 */
final class CropAnswers {

    static final int MAX_CANDIDATES = 3;
    static final int MIN_CHECKLIST = 3;
    static final int MAX_CHECKLIST = 6;
    static final int MAX_PER_CATEGORY = 2;
    static final int MAX_CHECKLIST_TEXT = 100;
    static final int MAX_CROP_LENGTH = 30;

    /** 작물 이름: 글자·숫자·공백·괄호·가운뎃점·하이픈. 줄바꿈과 문장 부호를 넣어 지시문을 만들기 어렵게 한다. */
    private static final Pattern CROP_NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} ()·-]+");

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private static final String CHECKLIST_SCHEMA = """
            {"type":"array","items":{"type":"object",
              "properties":{
                "category":{"type":"string","enum":["STORAGE","SORTING","PACKING"]},
                "text":{"type":"string"}},
              "required":["category","text"],"additionalProperties":false}}""";

    static final AiResponseFormat PHOTO_FORMAT =
            new AiResponseFormat("crop_photo_coaching", """
            {"type":"object",
             "properties":{
               "isCrop":{"type":"boolean"},
               "candidates":{"type":"array","items":{"type":"object",
                 "properties":{
                   "name":{"type":"string"},
                   "confidence":{"type":"string","enum":["HIGH","MEDIUM","LOW"]}},
                 "required":["name","confidence"],"additionalProperties":false}},
               "checklist":%s},
             "required":["isCrop","candidates","checklist"],"additionalProperties":false}
            """.formatted(CHECKLIST_SCHEMA));

    static final AiResponseFormat CONFIRMED_FORMAT =
            new AiResponseFormat("crop_coaching", """
            {"type":"object",
             "properties":{
               "isCrop":{"type":"boolean"},
               "checklist":%s},
             "required":["isCrop","checklist"],"additionalProperties":false}
            """.formatted(CHECKLIST_SCHEMA));

    private CropAnswers() {}

    record Guess(String name, Confidence confidence) {}

    /** @param candidates 확신이 높은 순. @param checklist 코칭하지 않는 답(작물 아님·확신 낮음)이면 비어 있다 */
    record Answer(boolean crop, List<Guess> candidates, boolean droppedHigh, List<ChecklistItem> checklist) {

        /** 확신이 높은 후보가 정확히 하나이고 버린 HIGH 후보가 없을 때만 확인 없이 코칭한다. */
        boolean confident() {
            return !droppedHigh
                    && candidates.stream()
                                    .filter(c -> c.confidence() == Confidence.HIGH)
                                    .count()
                            == 1;
        }
    }

    private record Candidates(List<Guess> kept, boolean droppedHigh) {}

    private static final class Invalid extends RuntimeException {

        Invalid(String reason) {
            super(reason, null, false, false);
        }
    }

    static Optional<String> photoRejection(AiConversationResult result) {
        return rejection(() -> photo(result));
    }

    static Optional<String> confirmedRejection(AiConversationResult result) {
        return rejection(() -> confirmed(result));
    }

    private static Optional<String> rejection(Runnable parse) {
        try {
            parse.run();
            return Optional.empty();
        } catch (Invalid e) {
            return Optional.of(e.getMessage());
        }
    }

    static Answer photo(AiConversationResult result) {
        JsonNode root = object(result, Set.of("isCrop", "candidates", "checklist"));
        if (!bool(root, "isCrop")) {
            return new Answer(false, List.of(), false, List.of());
        }
        Candidates candidates = candidates(array(root, "candidates"));
        Answer answer = new Answer(true, candidates.kept(), candidates.droppedHigh(), List.of());
        // 확신이 낮으면 확인 단계에서 다시 만들므로 이 단계의 체크리스트는 쓰지도 검사하지도 않는다.
        return answer.confident() ? new Answer(true, candidates.kept(), false, checklist(root)) : answer;
    }

    static Answer confirmed(AiConversationResult result) {
        JsonNode root = object(result, Set.of("isCrop", "checklist"));
        return bool(root, "isCrop")
                ? new Answer(true, List.of(), false, checklist(root))
                : new Answer(false, List.of(), false, List.of());
    }

    /** 앞뒤 공백을 지우고 연속 공백을 하나로 줄인 작물 이름. 길이·문자 규칙에 맞지 않으면 비어 있다. */
    static Optional<String> cropName(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String name = raw.strip().replaceAll(" {2,}", " ");
        boolean valid = !name.isEmpty()
                && name.codePointCount(0, name.length()) <= MAX_CROP_LENGTH
                && CROP_NAME.matcher(name).matches()
                && name.codePoints().anyMatch(Character::isLetter);
        return valid ? Optional.of(name) : Optional.empty();
    }

    /**
     * 확신이 높은 순(알 수 없는 값은 뒤)으로 세워 앞의 {@value #MAX_CANDIDATES}개만 검증한다. 같은 이름은 확신이 높은 하나로 친다. 잘못된 후보는 버리며, 하나도 남지 않으면 첫 사유로
     * 거부한다.
     */
    private static Candidates candidates(JsonNode nodes) {
        Map<String, Guess> kept = new LinkedHashMap<>();
        Invalid dropped = null;
        boolean droppedHigh = false;
        int taken = 0;
        for (JsonNode node : nodes.valueStream()
                .sorted(Comparator.comparingInt(CropAnswers::rank))
                .toList()) {
            if (taken == MAX_CANDIDATES) {
                break;
            }
            try {
                fields(node, Set.of("name", "confidence"));
                String name = cropName(string(node, "name")).orElseThrow(() -> new Invalid("CANDIDATE_NAME"));
                Guess guess = new Guess(name, value(Confidence.class, string(node, "confidence")));
                if (kept.putIfAbsent(name, guess) == null) {
                    taken++;
                }
            } catch (Invalid e) {
                dropped = dropped == null ? e : dropped;
                droppedHigh |= rank(node) == Confidence.HIGH.ordinal();
                taken++;
            }
        }
        if (kept.isEmpty()) {
            throw dropped == null ? new Invalid("NO_CANDIDATE") : dropped;
        }
        return new Candidates(List.copyOf(kept.values()), droppedHigh);
    }

    private static int rank(JsonNode candidate) {
        String confidence = candidate.path("confidence").asString("");
        for (Confidence constant : Confidence.values()) {
            if (constant.name().equals(confidence)) {
                return constant.ordinal();
            }
        }
        return Confidence.values().length;
    }

    /**
     * 앞의 {@value #MAX_CHECKLIST}개만 검증한다. 잘못된 항목은 버리며, {@value #MIN_CHECKLIST}개가 남지 않으면 첫 사유로 거부한다. 남은 것은 분류마다 앞의
     * {@value #MAX_PER_CATEGORY}개만 쓴다.
     */
    private static List<ChecklistItem> checklist(JsonNode root) {
        List<ChecklistItem> items = new ArrayList<>();
        Invalid dropped = null;
        for (JsonNode node :
                array(root, "checklist").valueStream().limit(MAX_CHECKLIST).toList()) {
            try {
                items.add(checklistItem(node));
            } catch (Invalid e) {
                dropped = dropped == null ? e : dropped;
            }
        }
        if (items.size() < MIN_CHECKLIST) {
            throw dropped == null ? new Invalid("CHECKLIST_TOO_SHORT") : dropped;
        }
        return trim(items);
    }

    /** 분류가 하나뿐이라 다듬으면 {@value #MIN_CHECKLIST}개가 안 될 때는 거부하지 않고 앞의 {@value #MIN_CHECKLIST}개를 쓴다. */
    private static List<ChecklistItem> trim(List<ChecklistItem> items) {
        Map<Category, Integer> counts = new EnumMap<>(Category.class);
        List<ChecklistItem> trimmed = items.stream()
                .filter(item -> counts.merge(item.category(), 1, Integer::sum) <= MAX_PER_CATEGORY)
                .toList();
        return trimmed.size() >= MIN_CHECKLIST ? trimmed : List.copyOf(items.subList(0, MIN_CHECKLIST));
    }

    private static ChecklistItem checklistItem(JsonNode node) {
        fields(node, Set.of("category", "text"));
        String text = string(node, "text").strip();
        if (text.isEmpty() || text.codePointCount(0, text.length()) > MAX_CHECKLIST_TEXT) {
            throw new Invalid("CHECKLIST_TEXT");
        }
        return new ChecklistItem(value(Category.class, string(node, "category")), text);
    }

    private static JsonNode object(AiConversationResult result, Set<String> names) {
        if (result.finishReason() == AiFinishReason.LENGTH) {
            throw new Invalid("TRUNCATED");
        }
        if (result.finishReason() == AiFinishReason.CONTENT_FILTER || result.text() == null) {
            throw new Invalid("NO_ANSWER");
        }
        JsonNode root;
        try {
            root = JSON.readTree(result.text());
        } catch (JacksonException e) {
            throw new Invalid("NOT_JSON");
        }
        fields(root, names);
        return root;
    }

    /** 객체이며 속성이 정확히 {@code names}인가({@code additionalProperties:false} + 전체 {@code required}). */
    private static void fields(JsonNode node, Set<String> names) {
        if (!node.isObject() || !Set.copyOf(node.propertyNames()).equals(names)) {
            throw new Invalid("FIELDS");
        }
    }

    private static boolean bool(JsonNode node, String name) {
        JsonNode value = node.path(name);
        if (!value.isBoolean()) {
            throw new Invalid("TYPE");
        }
        return value.booleanValue();
    }

    private static String string(JsonNode node, String name) {
        JsonNode value = node.path(name);
        if (!value.isString()) {
            throw new Invalid("TYPE");
        }
        return value.stringValue();
    }

    private static JsonNode array(JsonNode node, String name) {
        JsonNode value = node.path(name);
        if (!value.isArray()) {
            throw new Invalid("TYPE");
        }
        return value;
    }

    private static <E extends Enum<E>> E value(Class<E> type, String name) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        throw new Invalid("ENUM");
    }
}
