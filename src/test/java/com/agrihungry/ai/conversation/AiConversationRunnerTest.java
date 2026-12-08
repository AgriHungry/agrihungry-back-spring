package com.agrihungry.ai.conversation;

import static com.agrihungry.ai.support.AiTestSettings.PROFILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.openai.OpenAiCompatibleAiClient;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.ai.support.AiTestSettings;
import com.agrihungry.ai.support.FakeGmsServer;
import com.agrihungry.ai.support.FakeGmsServer.Reply;
import com.agrihungry.ai.support.RecordingTool;
import com.agrihungry.ai.tool.AiToolRegistry;
import com.agrihungry.ai.usage.AiUsageEntry;
import com.agrihungry.ai.usage.AiUsageRecorder;
import com.agrihungry.ai.usage.AiUsageStatus;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 가짜 GMS + 실제 클라이언트로 도구 반복·오류 처리·기록 내용을 확인한다. 한도와 기록 저장소는 대역이다(실물은 통합 테스트). */
class AiConversationRunnerTest {

    private static final long MEMBER = 42L;
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-08T12:00:00+09:00");

    private final FakeGmsServer gms = new FakeGmsServer();
    private final AiTestSettings settings = new AiTestSettings();
    private final RecordingTool lookup = new RecordingTool("lookup");
    private final RecordingTool unlisted = new RecordingTool("unlisted");
    private final AiQuota quota = mock(AiQuota.class);
    private final AiUsageRecorder recorder = mock(AiUsageRecorder.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ClockConfig.KST);

    AiConversationRunnerTest() {
        settings.tools = List.of("lookup");
        settings.prompt = new AiProperties.Prompt("ai-test", 1);
    }

    @AfterEach
    void close() {
        gms.close();
    }

    private AiConversationRunner runner() {
        return runner(gms.baseUrl());
    }

    private AiConversationRunner runner(String baseUrl) {
        AiProperties properties = settings.build(baseUrl);
        return new AiConversationRunner(
                new OpenAiCompatibleAiClient(properties),
                properties,
                new AiToolRegistry(List.of(lookup, unlisted), properties),
                new AiPromptLoader(properties),
                quota,
                recorder,
                clock);
    }

    /** 경과 시간 대역을 쓰는 실행기. */
    private AiConversationRunner runner(AtomicLong nanos) {
        AiProperties properties = settings.build(gms.baseUrl());
        return new AiConversationRunner(
                new OpenAiCompatibleAiClient(properties),
                properties,
                new AiToolRegistry(List.of(lookup, unlisted), properties),
                new AiPromptLoader(properties),
                quota,
                recorder,
                clock,
                nanos::get);
    }

    private static AiConversationRequest ask(String question) {
        return new AiConversationRequest(PROFILE, MEMBER, List.of(new AiMessage.User(question)));
    }

    private AiUsageEntry recorded() {
        ArgumentCaptor<AiUsageEntry> entry = ArgumentCaptor.forClass(AiUsageEntry.class);
        verify(recorder).record(entry.capture());
        return entry.getValue();
    }

    @Test
    @DisplayName("도구 호출 1회 → 결과 전달 → 최종 답. 프롬프트를 앞에 붙이고 토큰을 합산하며 한도는 질문당 한 번이다")
    void toolRoundTrip() {
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{\"item\":\"onion\"}", 20, 5));
        gms.enqueue(FakeGmsServer.text("양파는 1,000원", 40, 8));
        lookup.behavior = arguments -> "{\"price\":1000}";

        AiConversationResult result = runner().run(ask("양파값"));

        assertThat(result.text()).isEqualTo("양파는 1,000원");
        assertThat(result.usage()).isEqualTo(new AiUsage(60, 13));
        assertThat(result.promptVersion()).isEqualTo("ai-test.v1");
        assertThat(result.toolExecutions())
                .containsExactly(new AiToolExecution("lookup", "{\"item\":\"onion\"}", "{\"price\":1000}", false));
        verify(quota).consume(PROFILE, MEMBER, NOW);
        verify(quota, never()).refund(anyString(), anyLong(), any());

        JsonNode first = gms.requests().getFirst().json();
        assertThat(first.path("messages").path(0).path("content").stringValue()).contains("테스트용 도우미");
        assertThat(first.path("tools").size()).isEqualTo(1);
        JsonNode second = gms.requests().get(1).json().path("messages");
        assertThat(second.path(2).path("role").stringValue()).isEqualTo("assistant");
        assertThat(second.path(3).path("role").stringValue()).isEqualTo("tool");
        assertThat(second.path(3).path("tool_call_id").stringValue()).isEqualTo("call_1");
        assertThat(second.path(3).path("content").stringValue()).isEqualTo("{\"price\":1000}");

        AiUsageEntry entry = recorded();
        assertThat(entry.status()).isEqualTo(AiUsageStatus.SUCCESS);
        assertThat(entry.tools()).containsExactly("lookup");
        assertThat(entry.usage()).isEqualTo(new AiUsage(60, 13));
        assertThat(entry.question()).isEqualTo("양파값");
        assertThat(entry.answer()).isEqualTo("양파는 1,000원");
        assertThat(entry.promptVersion()).isEqualTo("ai-test.v1");
        assertThat(entry.model()).isEqualTo("gpt-4o-mini-2024-07-18");
    }

    @Test
    @DisplayName("회원 ID는 AI 인자가 아니라 서버 문맥으로만 들어간다")
    void memberComesFromServerContextOnly() {
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{\"memberId\":999}", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        runner().run(ask("q"));

        RecordingTool.Call call = lookup.calls.getFirst();
        assertThat(call.context().memberId()).isEqualTo(MEMBER);
        assertThat(call.context().requestedAt()).isEqualTo(NOW);
        // 모델에 알려 주는 입력에도 회원 식별자는 없다.
        assertThat(gms.requests().getFirst().body()).doesNotContain("memberId").doesNotContain("\"42\"");
    }

    @Test
    @DisplayName("도구 반복이 상한(3)을 넘으면 중단하고 AI_UNAVAILABLE, 기록은 TOOL_LIMIT")
    void toolRoundLimit() {
        gms.always(Reply.of(200, FakeGmsServer.toolCall("call_x", "lookup", "{}", 1, 1)));

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(gms.requests()).hasSize(4);
        assertThat(lookup.calls).hasSize(3);
        assertThat(recorded().status()).isEqualTo(AiUsageStatus.TOOL_LIMIT);
        assertThat(recorded().usage()).isEqualTo(new AiUsage(4, 4));
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("도구 실행 오류는 모델에게 오류 결과로 돌려주고 예외 메시지는 보내지 않는다")
    void toolFailureBecomesResult() {
        lookup.behavior = arguments -> {
            throw new IllegalStateException("INTERNAL-DETAIL");
        };
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.text("지금은 알 수 없어요", 1, 1));

        AiConversationResult result = runner().run(ask("q"));

        assertThat(result.text()).isEqualTo("지금은 알 수 없어요");
        assertThat(result.toolExecutions().getFirst().failed()).isTrue();
        assertThat(toolContentSent()).isEqualTo("{\"error\":\"TOOL_FAILED\"}");
        assertThat(gms.requests().get(1).body()).doesNotContain("INTERNAL-DETAIL");
        assertThat(recorded().status()).isEqualTo(AiUsageStatus.SUCCESS);
    }

    @Test
    @DisplayName("4xx 업무 예외는 코드를 돌려주고, 잘못된 인자는 도구를 실행하지 않는다")
    void businessErrorAndBadArguments() {
        lookup.behavior = arguments -> {
            throw new BusinessException(ErrorCode.ITEM_NOT_FOUND);
        };
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.toolCall("call_2", "lookup", "not json", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        AiConversationResult result = runner().run(ask("q"));

        assertThat(result.toolExecutions().get(0).resultJson()).contains("\"error\":\"ITEM_NOT_FOUND\"");
        assertThat(result.toolExecutions().get(1).resultJson()).isEqualTo("{\"error\":\"INVALID_ARGUMENTS\"}");
        assertThat(lookup.calls).hasSize(1);
    }

    @Test
    @DisplayName("용도 설정에 없는 도구는 등록돼 있어도 실행하지 않고 알려 주지도 않는다")
    void unlistedToolIsRefused() {
        gms.enqueue(FakeGmsServer.toolCall("call_1", "unlisted", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        runner().run(ask("q"));

        assertThat(unlisted.calls).isEmpty();
        assertThat(toolContentSent()).isEqualTo("{\"error\":\"TOOL_NOT_ALLOWED\"}");
        assertThat(gms.requests().getFirst().body()).doesNotContain("unlisted");
        assertThat(recorded().tools()).isEmpty();
    }

    @Test
    @DisplayName("한도 초과는 제공처를 부르지 않고 AI_QUOTA_EXCEEDED, 기록도 반환도 하지 않는다")
    void quotaExceeded() {
        doThrow(new BusinessException(ErrorCode.AI_QUOTA_EXCEEDED)).when(quota).consume(PROFILE, MEMBER, NOW);

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_QUOTA_EXCEEDED);

        assertThat(gms.requests()).isEmpty();
        verifyNoInteractions(recorder);
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("제공처 실패는 상태를 기록하고 같은 오류를 던진다")
    void providerFailureIsRecorded() {
        gms.always(Reply.of(429, "{}"));

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(recorded().status()).isEqualTo(AiUsageStatus.UNAVAILABLE);
        assertThat(recorded().question()).isEqualTo("q");
        assertThat(recorded().answer()).isNull();
        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @Test
    @DisplayName("한도 저장소 장애로 받지 못한 질문은 UNAVAILABLE로 기록하되 반환하지 않는다")
    void notAcceptedIsNotRefunded() {
        doThrow(new BusinessException(ErrorCode.AI_UNAVAILABLE)).when(quota).consume(PROFILE, MEMBER, NOW);

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(recorded().status()).isEqualTo(AiUsageStatus.UNAVAILABLE);
        assertThat(recorded().question()).isNull();
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("제공처 504는 AI_TIMEOUT으로 한 번 반환한다")
    void timeoutIsRefunded() {
        gms.always(Reply.of(504, "{}"));

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_TIMEOUT);

        assertThat(recorded().status()).isEqualTo(AiUsageStatus.TIMEOUT);
        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503, 504})
    @DisplayName("제공처 429·5xx(504 포함)로 끝난 질문은 한 번 반환한다")
    void transientStatusIsRefunded(int status) {
        gms.always(Reply.of(status, "{}"));

        assertCode(() -> runner().run(ask("q")), status == 504 ? ErrorCode.AI_TIMEOUT : ErrorCode.AI_UNAVAILABLE);

        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @Test
    @DisplayName("연결 실패로 끝난 질문은 한 번 반환한다")
    void connectionFailureIsRefunded() {
        String baseUrl = gms.baseUrl();
        gms.close();

        assertCode(() -> runner(baseUrl).run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("응답 시간 초과(헤더 전·본문 중)로 끝난 질문은 한 번 반환한다")
    void responseTimeoutIsRefunded(boolean beforeHeaders) {
        settings.timeout = Duration.ofMillis(400);
        Duration late = Duration.ofSeconds(3);
        gms.always(new Reply(
                200,
                FakeGmsServer.text("늦음", 1, 1),
                beforeHeaders ? late : Duration.ZERO,
                beforeHeaders ? Duration.ZERO : late));

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_TIMEOUT);

        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    static List<Reply> notTransient() {
        return List.of(
                Reply.of(400, "{}"),
                Reply.of(401, "{}"),
                Reply.of(404, "{}"),
                Reply.of(302, ""),
                Reply.of(200, "not-json"),
                Reply.of(200, "{\"choices\":[]}"));
    }

    @ParameterizedTest
    @MethodSource("notTransient")
    @DisplayName("제공처 4xx(429 제외)·redirect·읽을 수 없는 응답은 AI_UNAVAILABLE로 기록하되 반환하지 않는다")
    void otherProviderFailureIsNotRefunded(Reply reply) {
        gms.always(reply);

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(recorded().status()).isEqualTo(AiUsageStatus.UNAVAILABLE);
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("반환 여부는 마지막 시도로 정한다: 5xx 뒤 재시도가 4xx면 반환하지 않는다")
    void lastAttemptDecidesRefund() {
        gms.enqueue(Reply.of(500, "{}"));
        gms.enqueue(Reply.of(400, "{}"));

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        assertThat(gms.requests()).hasSize(2);
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("그 밖의 오류는 ERROR로 기록하고 반환하지 않는다")
    void otherErrorIsNotRefunded() {
        doThrow(new IllegalStateException("boom")).when(quota).consume(PROFILE, MEMBER, NOW);

        assertThatThrownBy(() -> runner().run(ask("q"))).isInstanceOf(IllegalStateException.class);

        assertThat(recorded().status()).isEqualTo(AiUsageStatus.ERROR);
        verify(quota, never()).refund(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("문구가 없는 4xx 업무 예외는 코드의 기본 문구로 돌려주고 요청은 성공한다")
    void businessErrorWithoutMessage() {
        lookup.behavior = arguments -> {
            throw new BusinessException(ErrorCode.ITEM_NOT_FOUND, null);
        };
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        AiConversationResult result = runner().run(ask("q"));

        assertThat(result.text()).isEqualTo("답");
        JsonNode sent = JsonMapper.builder().build().readTree(toolContentSent());
        assertThat(sent.path("error").stringValue()).isEqualTo("ITEM_NOT_FOUND");
        assertThat(sent.path("message").stringValue()).isEqualTo(ErrorCode.ITEM_NOT_FOUND.getMessage());
    }

    @Test
    @DisplayName("선언하지 않은 checked 예외를 던지는 도구도 요청을 끝내지 않는다")
    void sneakyCheckedExceptionBecomesResult() {
        lookup.behavior = arguments -> sneaky(new IOException("INTERNAL-DETAIL"));
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        assertThat(runner().run(ask("q")).text()).isEqualTo("답");
        assertThat(toolContentSent()).isEqualTo("{\"error\":\"TOOL_FAILED\"}");
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> String sneaky(Throwable error) throws T {
        throw (T) error;
    }

    @Test
    @DisplayName("인자 검사에서 걸려 실행하지 않은 도구는 기록의 tools에 넣지 않는다")
    void rejectedArgumentsAreNotRecordedAsUsed() {
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "not json", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        runner().run(ask("q"));

        assertThat(lookup.calls).isEmpty();
        assertThat(recorded().tools()).isEmpty();
    }

    @Test
    @DisplayName("꺼져 있거나 키가 없으면 한도를 쓰지 않고 기록하지 않는다")
    void offDoesNotConsume() {
        settings.enabled = false;
        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);
        settings.enabled = true;
        settings.apiKey = "";
        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_UNAVAILABLE);

        verifyNoInteractions(quota, recorder);
        assertThat(gms.requests()).isEmpty();
    }

    @Test
    @DisplayName("질문 전체 시간 예산을 넘기면 다음 모델 호출 없이 AI_TIMEOUT으로 끝내고 횟수를 돌려준다")
    void conversationBudgetStopsNextCall() {
        AtomicLong nanos = new AtomicLong();
        lookup.behavior = arguments -> {
            nanos.addAndGet(Duration.ofSeconds(45).toNanos());
            return "{}";
        };
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 3, 2));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        assertCode(() -> runner(nanos).run(ask("q")), ErrorCode.AI_TIMEOUT);

        assertThat(gms.requests()).hasSize(1);
        assertThat(recorded().status()).isEqualTo(AiUsageStatus.TIMEOUT);
        assertThat(recorded().usage()).isEqualTo(new AiUsage(3, 2));
        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @Test
    @DisplayName("예산이 남아 있으면 다음 호출을 한다")
    void conversationBudgetNotYetExceeded() {
        AtomicLong nanos = new AtomicLong();
        lookup.behavior = arguments -> {
            nanos.addAndGet(Duration.ofSeconds(40).toNanos());
            return "{}";
        };
        gms.enqueue(FakeGmsServer.toolCall("call_1", "lookup", "{}", 1, 1));
        gms.enqueue(FakeGmsServer.text("답", 1, 1));

        assertThat(runner(nanos).run(ask("q")).text()).isEqualTo("답");
    }

    @Test
    @DisplayName("호출 하나의 응답 제한도 남은 예산을 넘지 않는다")
    void callTimeoutIsCappedByRemainingBudget() {
        settings.timeout = Duration.ofSeconds(10);
        settings.maxConversationTime = Duration.ofMillis(500);
        gms.always(new Reply(200, FakeGmsServer.text("늦음", 1, 1), Duration.ofSeconds(4), Duration.ZERO));
        long started = System.nanoTime();

        assertCode(() -> runner().run(ask("q")), ErrorCode.AI_TIMEOUT);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        verify(quota).refund(PROFILE, MEMBER, NOW);
    }

    @Test
    @DisplayName("DB 트랜잭션 안에서는 부를 수 없다")
    void refusesInsideTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> runner().run(ask("q"))).isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(quota, recorder);
    }

    private String toolContentSent() {
        JsonNode messages = gms.requests().get(1).json().path("messages");
        return messages.path(messages.size() - 1).path("content").stringValue();
    }

    @Test
    @DisplayName("횟수를 쓰지 않는 실행: 한도를 쓰지도, 일시 장애에 돌려주지도 않고 기록은 남긴다")
    void withoutQuotaNeitherConsumesNorRefunds() {
        gms.enqueue(Reply.of(429, "{}"));

        assertCode(() -> runner().run(ask("q").withoutQuota()), ErrorCode.AI_UNAVAILABLE);

        verify(quota, never()).consume(anyString(), anyLong(), any());
        verify(quota, never()).refund(anyString(), anyLong(), any());
        assertThat(recorded().status()).isEqualTo(AiUsageStatus.UNAVAILABLE);
        assertThat(recorded().question()).isEqualTo("q");
    }

    @Test
    @DisplayName("기본 요청은 그대로 한도를 쓴다(price-chat 경로)")
    void defaultRequestCountsAgainstQuota() {
        AiConversationRequest request = ask("q");

        assertThat(request.countsAgainstQuota()).isTrue();
        assertThat(request.answerValidator()).isNull();
        runner().run(request);

        verify(quota).consume(PROFILE, MEMBER, NOW);
    }

    @Test
    @DisplayName("기능이 거부한 답: AI_UNAVAILABLE, 횟수 반환 없음, INVALID_RESPONSE로 기록하고 답 원문은 남기지 않는다")
    void rejectedAnswer() {
        gms.enqueue(FakeGmsServer.text("RAW-MODEL-TEXT", 7, 3));

        assertCode(
                () -> runner().run(ask("q").validatedBy(result -> java.util.Optional.of("NOT_JSON"))),
                ErrorCode.AI_UNAVAILABLE);

        verify(quota).consume(PROFILE, MEMBER, NOW);
        verify(quota, never()).refund(anyString(), anyLong(), any());
        AiUsageEntry entry = recorded();
        assertThat(entry.status()).isEqualTo(AiUsageStatus.INVALID_RESPONSE);
        assertThat(entry.answer()).isNull();
        assertThat(entry.usage()).isEqualTo(new AiUsage(7, 3));
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
