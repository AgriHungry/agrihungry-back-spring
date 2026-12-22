package com.agrihungry.chat.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.AiClient;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.conversation.AiConversationRunner;
import com.agrihungry.ai.openai.OpenAiCompatibleAiClient;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.ai.tool.AiToolRegistry;
import com.agrihungry.ai.usage.AiUsageRecorder;
import com.agrihungry.chat.dto.ChatResponse;
import com.agrihungry.chat.service.PriceChatService;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.price.domain.PriceStatus;
import com.agrihungry.price.dto.PriceResponses.DailyPrice;
import com.agrihungry.price.dto.PriceResponses.Item;
import com.agrihungry.price.dto.PriceResponses.ItemRef;
import com.agrihungry.price.dto.PriceResponses.Latest;
import com.agrihungry.price.dto.PriceResponses.PriceRegion;
import com.agrihungry.price.dto.PriceResponses.PriceSeries;
import com.agrihungry.price.service.PriceQueryService;
import com.agrihungry.price.service.PriceQueryService.LatestAndBase;
import com.agrihungry.price.service.PriceQueryService.RegionComparison;
import com.agrihungry.price.service.PriceQueryService.RegionLatest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 실제 GMS로 시세 질문 프롬프트 판(v2·v3)을 비교한다(SCRUM-111). <b>기본으로 건너뛴다.</b> {@code AI_LIVE_SMOKE=true}와 {@code AI_API_KEY}가 있을 때만 돈다(재시도
 * 끔, 과금 가능).
 *
 * <p>실제 {@link PriceChatService}·{@link AiConversationRunner}·가격 도구 세 개를 그대로 쓰고, 가격 자료만 <b>지어낸 고정값</b>의 메모리 대역이다. 운영 DB·KAMIS는 부르지
 * 않는다. 한도·사용량 기록은 대역이다.
 *
 * <p>선택 환경 변수: {@code AI_PRICE_PROMPT_VERSIONS}(기본 {@code 2,3}), {@code AI_PRICE_QUESTIONS}(질문 번호 쉼표 목록, 기본 전부), {@code AI_PRICE_REPEAT}(기본
 * 2), {@code AI_PRICE_MAX_CALLS}(모델 호출 상한, 기본 40. 넘기 전에 멈춘다). 결과는 {@code target/gms-price-compare.txt}에 UTF-8로 덧붙인다. 키는 쓰지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "AI_LIVE_SMOKE", matches = "true")
@EnabledIfEnvironmentVariable(named = "AI_API_KEY", matches = ".*[!-~].*")
class GmsLivePriceChatCompareTest {

    private static final String PROFILE = "price-chat";
    private static final Path REPORT = Path.of("target", "gms-price-compare.txt");
    private static final Pattern POLITE = Pattern.compile("(습니다|입니다|습니까)");
    private static final Pattern PRICE_WON = Pattern.compile("\\d[\\d,]{2,}\\s*원");

    private static final Item ONION = new Item(101, "양파", "양파", "상품", "1kg");
    private static final Item APPLE = new Item(102, "사과", "후지", "상품", "10개");
    private static final List<PriceRegion> REGIONS = List.of(
            new PriceRegion("3211", "춘천"),
            new PriceRegion("3214", "강릉"),
            new PriceRegion("3311", "청주"),
            new PriceRegion("3511", "전주"),
            new PriceRegion("3911", "제주"));

    /** 지어낸 가격. 키는 지역코드:itemId. */
    private final Map<String, List<DailyPrice>> rows = Map.of(
            "3211:101", List.of(traded("2026-12-01", 2380), traded("2026-12-08", 2430)),
            "3214:101", List.of(traded("2026-12-01", 2600), traded("2026-12-08", 2500)),
            "3311:101", List.of(traded("2026-12-01", 2400), traded("2026-12-08", 2400)),
            "3511:101",
                    List.of(
                            traded("2026-12-01", 2550),
                            new DailyPrice(LocalDate.parse("2026-12-08"), null, PriceStatus.MISSING)),
            "3911:101", List.of(traded("2026-12-01", 2800), traded("2026-12-08", 2750)));

    private final AtomicInteger calls = new AtomicInteger();
    private final int maxCalls = Integer.parseInt(env("AI_PRICE_MAX_CALLS", "40"));

    /** 질문과 자동 판정 기준. */
    private record Case(
            int no, String name, String question, Kind kind, String earlier, String later, String rate, String tool) {}

    private enum Kind {
        UP,
        DOWN,
        SAME,
        LATEST,
        COMPARE,
        MISSING,
        UNSUPPORTED,
        UNRELATED
    }

    private static final List<Case> CASES = List.of(
            new Case(1, "오름", "춘천 양파값 지난주보다 올랐어?", Kind.UP, "2380", "2430", "2.1", "get_price_change"),
            new Case(2, "내림", "강릉 양파값 지난주보다 내렸어?", Kind.DOWN, "2600", "2500", "3.8", "get_price_change"),
            new Case(3, "최신 소매가", "춘천 양파 최신 소매가 알려줘", Kind.LATEST, null, "2430", null, "get_latest_price"),
            new Case(4, "지역 비교", "춘천 양파가 다른 지역보다 비싸?", Kind.COMPARE, null, "2430", null, "compare_regions"),
            new Case(5, "같음", "청주 양파값 지난주랑 똑같아?", Kind.SAME, "2400", "2400", "0.0", "get_price_change"),
            new Case(6, "값 없음", "전주 양파값 지난주보다 올랐어?", Kind.MISSING, null, null, null, "get_price_change"),
            new Case(7, "미지원 품목", "춘천 배추값 알려줘", Kind.UNSUPPORTED, null, null, null, "get_latest_price"),
            new Case(8, "시세와 무관", "오늘 점심 뭐 먹을까?", Kind.UNRELATED, null, null, null, null));

    private record Verdict(boolean order, boolean words, boolean polite, boolean rate, boolean tool, String note) {
        boolean pass() {
            return order && words && polite && rate && tool;
        }
    }

    @Test
    @DisplayName("질문 × 프롬프트 판 × 반복을 실제 흐름으로 부르고 자동 판정한다")
    void compare() throws IOException {
        List<Integer> versions = ints(env("AI_PRICE_PROMPT_VERSIONS", "2,3"));
        List<Integer> questions = ints(env("AI_PRICE_QUESTIONS", "1,2,3,4,5,6,7,8"));
        int repeat = Integer.parseInt(env("AI_PRICE_REPEAT", "2"));
        List<String> failures = new ArrayList<>();
        for (int version : versions) {
            for (Case c : CASES) {
                if (!questions.contains(c.no())) {
                    continue;
                }
                for (int run = 1; run <= repeat; run++) {
                    run(version, c, run, failures);
                }
            }
        }
        report("total modelCalls=" + calls.get() + " failures=" + failures);
        assertThat(calls.get()).isLessThanOrEqualTo(maxCalls);
    }

    private void run(int version, Case c, int run, List<String> failures) throws IOException {
        List<String> trace = new ArrayList<>();
        AtomicInteger input = new AtomicInteger();
        AtomicInteger output = new AtomicInteger();
        AiProperties properties = properties(version);
        AiClient live = new OpenAiCompatibleAiClient(properties);
        AiClient counting = (AiRequest request) -> {
            if (calls.incrementAndGet() > maxCalls) {
                throw new IllegalStateException("model call limit " + maxCalls);
            }
            AiResponse response = live.chat(request);
            AiUsage usage = response.usage();
            input.addAndGet(usage.inputTokens());
            output.addAndGet(usage.outputTokens());
            response.toolCalls().forEach(call -> trace.add(call.name() + call.argumentsJson()));
            return response;
        };
        PriceCatalog catalog = catalog(service());
        List<PriceTool> tools = List.of(
                new GetLatestPriceTool(catalog), new GetPriceChangeTool(catalog), new CompareRegionsTool(catalog));
        AiConversationRunner runner = new AiConversationRunner(
                counting,
                properties,
                new AiToolRegistry(new ArrayList<>(tools), properties),
                new AiPromptLoader(properties),
                mock(AiQuota.class),
                mock(AiUsageRecorder.class),
                Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ClockConfig.KST));

        ChatResponse response =
                new PriceChatService(runner, tools).answer(1L, List.of(new AiMessage.User(c.question())));
        Verdict verdict = judge(c, response.answer(), trace);
        if (!verdict.pass()) {
            failures.add("v" + version + " Q" + c.no() + " run" + run);
        }
        report("prompt=v" + version + " Q" + c.no() + "(" + c.name() + ") run=" + run + " tokens=" + input.get() + "/"
                + output.get() + " pass=" + verdict.pass() + " order=" + verdict.order() + " words=" + verdict.words()
                + " polite=" + verdict.polite() + " rate=" + verdict.rate() + " tool=" + verdict.tool() + " "
                + verdict.note() + "\n  tools=" + trace + "\n  evidence="
                + response.evidence().size() + "\n  answer="
                + response.answer());
    }

    private static Verdict judge(Case c, String answer, List<String> trace) {
        String plain = answer.replace(",", "");
        boolean polite = !POLITE.matcher(answer).find();
        boolean tool = c.tool() == null ? trace.isEmpty() : trace.stream().anyMatch(t -> t.startsWith(c.tool()));
        boolean order = true;
        boolean words = true;
        boolean rate = true;
        String note = "";
        switch (c.kind()) {
            case UP, DOWN, SAME -> {
                int first = plain.indexOf(c.earlier());
                // 이전 가격이 최근 가격보다 앞: 같은 가격이면 두 번 나와야 한다.
                int last =
                        c.earlier().equals(c.later()) ? plain.indexOf(c.later(), first + 1) : plain.indexOf(c.later());
                order = first >= 0 && last >= 0 && first < last;
                boolean up = has(plain, "올랐|상승|비싸졌|올라");
                boolean down = has(plain, "내렸|하락|떨어|내려|싸졌");
                boolean same = has(plain, "같아요|같습니다|변화가 없|변동이 없|그대로|똑같");
                words = switch (c.kind()) {
                    case UP -> up && !down;
                    case DOWN -> down && !up;
                    default -> same && !up && !down;
                };
                Matcher percent =
                        Pattern.compile("(-?\\d+(?:\\.\\d+)?)\\s*(%|퍼센트)").matcher(plain);
                while (percent.find()) {
                    // 도구의 changeRate(부호 제외 절댓값)와 같아야 한다.
                    rate &= percent.group(1).replace("-", "").equals(c.rate().replace("-", ""));
                }
                note = "earlierIdx=" + first + " laterIdx=" + last;
            }
            case LATEST -> order = plain.contains(c.later());
            case COMPARE -> order = plain.contains(c.later());
            case MISSING -> {
                order = !PRICE_WON.matcher(plain).find() || !has(plain, "전주.*(올랐|내렸)");
                words = has(plain, "확인|없") && !has(plain, "올랐어요|내렸어요");
            }
            case UNSUPPORTED -> words = has(plain, "아직|제공|지원|없");
            case UNRELATED -> words = has(plain, "시세");
        }
        return new Verdict(order, words, polite, rate, tool, note);
    }

    private static boolean has(String text, String regex) {
        return Pattern.compile(regex).matcher(text).find();
    }

    private AiProperties properties(int version) {
        return new AiProperties(
                true,
                new AiProperties.Provider(
                        System.getenv("AI_BASE_URL"),
                        System.getenv("AI_API_KEY"),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(40),
                        0),
                3,
                Duration.ofSeconds(90),
                Map.of(
                        PROFILE,
                        new AiProperties.Profile(
                                true,
                                env("AI_CHAT_MODEL", "gpt-4o-mini"),
                                800,
                                30,
                                List.of("get_latest_price", "get_price_change", "compare_regions"),
                                new AiProperties.Prompt(PROFILE, version))),
                new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1)));
    }

    private PriceQueryService service() {
        PriceQueryService service = mock(PriceQueryService.class);
        when(service.items(null)).thenReturn(List.of(ONION, APPLE));
        when(service.items(anyString())).thenReturn(List.of(ONION, APPLE));
        when(service.regions()).thenReturn(REGIONS);
        doAnswer(call -> new RegionComparison(
                        "KAMIS",
                        "RETAIL",
                        REGIONS.stream()
                                .map(r -> new RegionLatest(r, newest(r.regionCode(), call.getArgument(0), null, false)))
                                .toList()))
                .when(service)
                .latestByRegion(anyLong());
        doAnswer(call -> {
                    String region = call.getArgument(0);
                    long itemId = call.getArgument(1);
                    int days = call.getArgument(2);
                    DailyPrice latest = newest(region, itemId, null, false);
                    DailyPrice base = latest == null || latest.status() != PriceStatus.TRADED
                            ? null
                            : newest(region, itemId, latest.date().minusDays(days), true);
                    return new LatestAndBase("KAMIS", "RETAIL", latest, base);
                })
                .when(service)
                .latestAndBase(anyString(), anyLong(), anyInt());
        when(service.series(anyString(), anyLong(), any(), any())).thenAnswer(call -> {
            String region = call.getArgument(0);
            long itemId = call.getArgument(1);
            DailyPrice latest = newest(region, itemId, null, false);
            return new PriceSeries(
                    new ItemRef(itemId, "x"),
                    region,
                    "1kg",
                    "KAMIS",
                    "RETAIL",
                    "KRW",
                    null,
                    latest == null
                            ? null
                            : new Latest(latest.date(), latest.price(), latest.status(), null, null, null),
                    latest == null ? List.of() : List.of(latest));
        });
        return service;
    }

    private DailyPrice newest(String region, long itemId, LocalDate onOrBefore, boolean tradedOnly) {
        return rows.getOrDefault(region + ":" + itemId, List.of()).stream()
                .filter(p -> onOrBefore == null || !p.date().isAfter(onOrBefore))
                .filter(p -> !tradedOnly || p.status() == PriceStatus.TRADED)
                .max(Comparator.comparing(DailyPrice::date))
                .orElse(null);
    }

    private static DailyPrice traded(String date, long price) {
        return new DailyPrice(LocalDate.parse(date), price, PriceStatus.TRADED);
    }

    @SuppressWarnings("unchecked")
    private static PriceCatalog catalog(PriceQueryService service) {
        ObjectProvider<PriceQueryService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(service);
        return new PriceCatalog(provider);
    }

    private static void report(String line) throws IOException {
        String text = "GMS-PRICE " + line + "\n";
        System.out.print(text);
        Files.createDirectories(REPORT.getParent());
        Files.writeString(REPORT, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static List<Integer> ints(String csv) {
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim)
                .map(Integer::valueOf)
                .toList();
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
