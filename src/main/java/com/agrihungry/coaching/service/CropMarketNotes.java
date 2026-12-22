package com.agrihungry.coaching.service;

import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.chat.dto.ChatResponse.Evidence;
import com.agrihungry.chat.dto.ChatResponse.Link;
import com.agrihungry.chat.tool.PriceTool;
import com.agrihungry.coaching.dto.CropCoachingResponse.MarketNote;
import com.agrihungry.price.dto.PriceResponses.Item;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 지원 품목의 시세 흐름 메모. 모델을 쓰지 않는다: 숫자는 AI-1의 가격 도구를 서버가 직접 실행한 결과이고 문장은 고정 틀이다. 판매·출하 시점은 말하지 않는다.
 *
 * <ul>
 *   <li>지역코드가 있고 그 지역에서 조회되면: 최신 관측과 7일 전 이전 관측의 비교(근거 1건).
 *   <li>지역코드가 없거나 그 지역에서 조회할 수 없으면: 지역 비교의 가장 높은 곳과 낮은 곳(근거 최대 2건).
 *   <li>관측·가격이 없거나 조회에 실패하면 메모를 두지 않는다(코칭은 그대로 돌려준다).
 * </ul>
 */
@Slf4j
@Component
class CropMarketNotes {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int CHANGE_DAYS = 7;
    static final String CLOSING = " 시장 변화를 살펴볼 때 참고해 주세요. 소매가라서 농가가 받는 값과는 달라요.";

    private final Map<String, PriceTool> tools;
    private final Clock clock;

    CropMarketNotes(List<PriceTool> tools, Clock clock) {
        this.tools = tools.stream().collect(Collectors.toMap(PriceTool::name, Function.identity()));
        this.clock = clock;
    }

    Optional<MarketNote> of(long memberId, Item item, String regionCode) {
        AiToolContext context = new AiToolContext(memberId, OffsetDateTime.now(clock));
        String itemId = Long.toString(item.itemId());
        try {
            if (regionCode != null) {
                List<Evidence> found = evidence(
                        context, "get_price_change", Map.of("item", itemId, "region", regionCode, "days", CHANGE_DAYS));
                if (!found.isEmpty()) {
                    Evidence region = found.getFirst();
                    return region.observedAt() == null
                            ? Optional.empty()
                            : Optional.of(note(regionText(region), found));
                }
            }
            return compared(evidence(context, "compare_regions", Map.of("item", itemId)));
        } catch (RuntimeException e) {
            log.warn("crop market note failed. cause={}", e.getClass().getName());
            return Optional.empty();
        }
    }

    private List<Evidence> evidence(AiToolContext context, String name, Map<String, Object> arguments) {
        PriceTool tool = tools.get(name);
        String result = tool.execute(context, JSON.writeValueAsString(arguments));
        return tool.evidence(JSON.readTree(result));
    }

    /** 도구의 근거는 비싼 순서이고 가격 없는 지역은 뒤다. */
    private static Optional<MarketNote> compared(List<Evidence> all) {
        List<Evidence> priced = all.stream().filter(e -> e.price() != null).toList();
        if (priced.isEmpty()) {
            return Optional.empty();
        }
        Evidence high = priced.getFirst();
        Evidence low = priced.getLast();
        String head = high.itemName() + " " + high.unit() + " 최신 소매가(" + high.priceTypeLabel() + ")";
        if (priced.size() == 1) {
            return Optional.of(note(head + "는 " + at(high) + "에서만 확인돼요.", List.of(high)));
        }
        if (Objects.equals(high.price(), low.price())) {
            return Optional.of(note(head + "는 확인한 지역이 모두 " + won(high.price()) + "이에요.", List.of(high, low)));
        }
        return Optional.of(
                note(head + "는 지역마다 달라요. 가장 높은 곳은 " + at(high) + ", 가장 낮은 곳은 " + at(low) + "이에요.", List.of(high, low)));
    }

    private static String regionText(Evidence e) {
        String head = e.regionName() + " " + e.itemName() + " " + e.unit() + " 소매가(" + e.priceTypeLabel() + ")";
        if (e.price() == null) {
            return head + "는 " + day(e.observedAt()) + " 관측에 가격 값이 없어요.";
        }
        String latest = head + "는 " + day(e.observedAt()) + "에 " + won(e.price()) + "이었어요.";
        if (e.change() == null) {
            return latest + " 비교할 이전 관측이 없어요.";
        }
        String base = " " + day(e.baseObservedAt()) + "보다 ";
        if (e.change() == 0) {
            return latest + base + "달라지지 않았어요.";
        }
        return latest + base + won(Math.abs(e.change())) + (e.change() > 0 ? " 올랐어요." : " 내렸어요.");
    }

    private static MarketNote note(String text, List<Evidence> evidence) {
        return new MarketNote(
                text + CLOSING,
                evidence,
                evidence.stream().map(Link::chart).distinct().toList());
    }

    private static String at(Evidence e) {
        return e.regionName() + " " + won(e.price()) + "(" + day(e.observedAt()) + ")";
    }

    private static String won(long price) {
        return String.format(Locale.KOREA, "%,d원", price);
    }

    private static String day(LocalDate date) {
        return date.getMonthValue() + "월 " + date.getDayOfMonth() + "일";
    }
}
