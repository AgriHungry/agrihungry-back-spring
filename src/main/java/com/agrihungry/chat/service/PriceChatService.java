package com.agrihungry.chat.service;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.conversation.AiConversationRequest;
import com.agrihungry.ai.conversation.AiConversationResult;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.conversation.AiToolExecution;
import com.agrihungry.chat.dto.ChatResponse;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.dto.ChatResponse.Link;
import com.agrihungry.chat.tool.PriceTool;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI-1 시세 질문. 한도·프롬프트·도구 반복·기록은 {@link AiConversationRunner}가 한다. 트랜잭션을 두지 않는다(외부 호출).
 *
 * <p>근거와 차트 링크는 모델의 글이 아니라 <b>실패하지 않은 가격 도구 실행 결과</b>로만 만든다. 링크는 지역을 지정한 도구가 쓴 품목·지역마다 하나이고, 그런
 * 근거가 없이 지역 비교만 했으면 품목마다 최고가·최저가 지역 두 곳이다.
 */
@Service
public class PriceChatService {

    static final String PROFILE = "price-chat";

    static final int MAX_ANSWER_LENGTH = 2000;

    static final String NO_ANSWER = "답을 만들지 못했습니다. 질문을 바꿔서 다시 물어봐 주세요.";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiConversationRunner runner;
    private final Map<String, PriceTool> tools;

    public PriceChatService(AiConversationRunner runner, List<PriceTool> tools) {
        this.runner = runner;
        this.tools = tools.stream().collect(Collectors.toMap(PriceTool::name, Function.identity()));
    }

    public ChatResponse answer(long memberId, List<AiMessage> messages) {
        AiConversationResult result = runner.run(new AiConversationRequest(PROFILE, memberId, messages));

        Set<Evidence> evidence = new LinkedHashSet<>();
        List<Evidence> chosen = new ArrayList<>();
        List<Evidence> compared = new ArrayList<>();
        for (AiToolExecution execution : result.toolExecutions()) {
            PriceTool tool = tools.get(execution.name());
            if (tool == null || execution.failed()) {
                continue;
            }
            List<Evidence> found = tool.evidence(JSON.readTree(execution.resultJson()));
            evidence.addAll(found);
            (tool.regionSpecified() ? chosen : compared).addAll(found);
        }
        return new ChatResponse(
                text(result.text()),
                List.copyOf(evidence),
                links(chosen.isEmpty() ? highestAndLowest(compared) : chosen));
    }

    private static String text(String answer) {
        if (answer == null || answer.isBlank()) {
            return NO_ANSWER;
        }
        String text = answer.strip();
        return text.codePointCount(0, text.length()) <= MAX_ANSWER_LENGTH
                ? text
                : text.substring(0, text.offsetByCodePoints(0, MAX_ANSWER_LENGTH));
    }

    private static List<Evidence> highestAndLowest(List<Evidence> compared) {
        Map<Long, List<Evidence>> byItem = compared.stream()
                .filter(e -> e.price() != null)
                .collect(Collectors.groupingBy(Evidence::itemId, LinkedHashMap::new, Collectors.toList()));
        List<Evidence> picked = new ArrayList<>();
        byItem.values().forEach(rows -> {
            // 안정 정렬이라 같은 값은 지역 순서를 지킨다. 값이 모두 같아도 서로 다른 두 곳이 된다.
            List<Evidence> sorted = rows.stream()
                    .sorted(Comparator.comparing(Evidence::price).reversed())
                    .toList();
            picked.add(sorted.getFirst());
            picked.add(sorted.getLast());
        });
        return picked;
    }

    private static List<Link> links(List<Evidence> evidence) {
        return evidence.stream()
                .map(e -> new Link(
                        e.regionName() + " " + e.itemName() + " 가격 차트 보기",
                        "/prices?region=" + e.regionCode() + "&item=" + e.itemId()))
                .distinct()
                .toList();
    }
}
