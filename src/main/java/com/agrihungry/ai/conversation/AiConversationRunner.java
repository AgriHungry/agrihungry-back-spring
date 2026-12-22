package com.agrihungry.ai.conversation;

import com.agrihungry.ai.AiClient;
import com.agrihungry.ai.AiMessage;
import com.agrihungry.ai.AiRequest;
import com.agrihungry.ai.AiResponse;
import com.agrihungry.ai.AiToolCall;
import com.agrihungry.ai.AiToolDefinition;
import com.agrihungry.ai.AiTransientException;
import com.agrihungry.ai.AiUsage;
import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.prompt.AiPrompt;
import com.agrihungry.ai.prompt.AiPromptLoader;
import com.agrihungry.ai.quota.AiDailyLimits;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.ai.tool.AiTool;
import com.agrihungry.ai.tool.AiToolContext;
import com.agrihungry.ai.tool.AiToolRegistry;
import com.agrihungry.ai.usage.AiUsageEntry;
import com.agrihungry.ai.usage.AiUsageRecorder;
import com.agrihungry.ai.usage.AiUsageStatus;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 회원의 질문 하나를 처리한다: 스위치 확인 → 하루 한도 1회 사용 → 모델 호출과 도구 실행 반복 → 사용량 기록.
 *
 * <ul>
 *   <li>꺼짐·키 없음이면 한도를 쓰지 않고 기록하지 않는다.
 *   <li>한도는 모델 호출 수가 아니라 <b>질문 하나</b>를 센다. 받아들인 질문이 일시 장애({@link AiTransientException})로 끝나면 1회 돌려준다. 오류 코드가 같아도 그 밖의 실패(제공처 4xx·redirect·읽을
 *       수 없는 응답, 도구 반복 초과 등)는 돌려주지 않는다(회원이 유도해 한도를 우회할 수 있다).
 *   <li>한도 초과로 거절한 요청은 기록하지 않는다.
 *   <li>한도의 날짜와 기록의 {@code created_at}은 질문을 받은 시각 하나로 정한다.
 *   <li>질문 하나의 시간은 {@code app.ai.max-conversation-time}까지다. 다음 모델 호출 전에 넘었으면 부르지 않고 {@link AiTransientException#timeout()}(횟수 반환)이며, 각 호출에는 남은 시간을
 *       {@link AiRequest#timeLimit()}으로 준다. 실행 중인 도구는 끊지 않는다.
 *   <li>도구 결과를 돌려주는 횟수가 {@code app.ai.max-tool-rounds}를 넘으면 중단하고 {@code AI_UNAVAILABLE}(기록 상태 {@code TOOL_LIMIT}).
 *   <li>도구 하나의 실패는 요청을 끝내지 않고 모델에게 오류 결과로 돌려준다. 모델이 "지금은 알 수 없다"고 답하거나 인자를 고쳐 다시 부를 수 있고, 반복은 위 상한이 막는다.
 *       예외 메시지는 보내지 않는다(4xx {@link BusinessException}의 사용자용 코드·문구만).
 *   <li>{@link AiConversationRequest#countsAgainstQuota()}가 {@code false}면 한도를 쓰지도 돌려주지도 않는다. 그 밖은 같다.
 *   <li>{@link AiConversationRequest#answerValidator()}가 답을 거부하면 {@code AI_UNAVAILABLE}(횟수 반환 없음, 기록 상태 {@code INVALID_RESPONSE}, 답 원문은 기록하지 않음)이다. 로그에는
 *       거부 사유 코드만 남긴다.
 *   <li><b>DB 트랜잭션 안에서 부르지 않는다.</b> 외부 호출 동안 커넥션을 쥐게 된다.
 * </ul>
 */
@Slf4j
@Service
public class AiConversationRunner {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiClient client;
    private final AiProperties properties;
    private final AiToolRegistry registry;
    private final AiPromptLoader prompts;
    private final AiQuota quota;
    private final AiUsageRecorder recorder;
    private final Clock clock;
    private final LongSupplier nanoTime;

    @Autowired
    public AiConversationRunner(
            AiClient client,
            AiProperties properties,
            AiToolRegistry registry,
            AiPromptLoader prompts,
            AiQuota quota,
            AiUsageRecorder recorder,
            Clock clock) {
        this(client, properties, registry, prompts, quota, recorder, clock, System::nanoTime);
    }

    /** @param nanoTime 경과 시간을 재는 단조 시계. {@code clock}(벽시계)은 보정으로 뛸 수 있어 쓰지 않는다 */
    AiConversationRunner(
            AiClient client,
            AiProperties properties,
            AiToolRegistry registry,
            AiPromptLoader prompts,
            AiQuota quota,
            AiUsageRecorder recorder,
            Clock clock,
            LongSupplier nanoTime) {
        this.client = client;
        this.properties = properties;
        this.registry = registry;
        this.prompts = prompts;
        this.quota = quota;
        this.recorder = recorder;
        this.clock = clock;
        this.nanoTime = nanoTime;
    }

    /**
     * @throws BusinessException {@code AI_UNAVAILABLE}, {@code AI_TIMEOUT}, {@code AI_QUOTA_EXCEEDED}
     */
    public AiConversationResult run(AiConversationRequest request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("ai conversation must not run inside a transaction");
        }
        AiProperties.Profile profile = properties.profile(request.profile());
        if (!properties.available(request.profile())) {
            throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
        }
        Optional<AiPrompt> prompt = prompts.forProfile(request.profile());
        String promptVersion = prompt.map(AiPrompt::id).orElse(null);
        List<AiToolDefinition> tools = registry.definitions(request.profile());
        AiToolContext context = new AiToolContext(request.memberId(), OffsetDateTime.now(clock));

        long started = nanoTime.getAsLong();
        AiUsageStatus status = AiUsageStatus.ERROR;
        AiUsage usage = AiUsage.NONE;
        String model = profile.model();
        String answer = null;
        boolean accepted = false;
        boolean quotaExceeded = false;
        boolean refunded = false;
        Optional<AiDailyLimits.PaidUsage> paidUsage = Optional.empty();
        Set<String> usedTools = new LinkedHashSet<>();
        try {
            if (request.countsAgainstQuota()) {
                paidUsage = quota.consume(request.profile(), request.memberId(), context.requestedAt());
            }
            accepted = true;

            List<AiMessage> messages = new ArrayList<>();
            prompt.ifPresent(p -> messages.add(new AiMessage.Instruction(p.text())));
            messages.addAll(request.messages());
            List<AiToolExecution> executions = new ArrayList<>();

            for (int round = 0; ; round++) {
                Duration remaining = properties.maxConversationTime().minusNanos(nanoTime.getAsLong() - started);
                if (remaining.toMillis() <= 0) {
                    log.warn("ai conversation time limit exceeded. profile={} rounds={}", request.profile(), round);
                    throw AiTransientException.timeout();
                }
                AiResponse response = client.chat(
                        new AiRequest(request.profile(), messages, tools, request.responseFormat(), remaining));
                usage = usage.plus(response.usage());
                model = response.model();
                if (response.toolCalls().isEmpty()) {
                    AiConversationResult result = new AiConversationResult(
                            response.text(),
                            response.finishReason(),
                            List.copyOf(executions),
                            usage,
                            model,
                            promptVersion);
                    Optional<String> rejection = request.answerValidator() == null
                            ? Optional.empty()
                            : request.answerValidator().rejection(result);
                    if (rejection.isPresent()) {
                        log.warn("ai answer rejected. profile={} reason={}", request.profile(), rejection.get());
                        status = AiUsageStatus.INVALID_RESPONSE;
                        throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
                    }
                    status = AiUsageStatus.SUCCESS;
                    answer = response.text();
                    return result;
                }
                if (round >= properties.maxToolRounds()) {
                    log.warn("ai tool round limit exceeded. profile={} rounds={}", request.profile(), round);
                    status = AiUsageStatus.TOOL_LIMIT;
                    throw new BusinessException(ErrorCode.AI_UNAVAILABLE);
                }
                messages.add(new AiMessage.Assistant(response.text(), response.toolCalls()));
                for (AiToolCall call : response.toolCalls()) {
                    AiToolExecution execution = execute(request.profile(), context, call, usedTools);
                    executions.add(execution);
                    messages.add(new AiMessage.ToolResult(call.id(), execution.resultJson()));
                }
            }
        } catch (BusinessException e) {
            if (e.getErrorCode() == ErrorCode.AI_QUOTA_EXCEEDED) {
                // 거절한 요청은 기록하지 않는다. 한도를 넘긴 회원이 반복해 불러도 행이 늘지 않는다.
                quotaExceeded = true;
            } else if (status != AiUsageStatus.TOOL_LIMIT && status != AiUsageStatus.INVALID_RESPONSE) {
                status = AiUsageStatus.of(e.getErrorCode());
                if (accepted && request.countsAgainstQuota() && e instanceof AiTransientException) {
                    quota.refund(request.profile(), request.memberId(), context.requestedAt());
                    refunded = true;
                }
            }
            throw e;
        } finally {
            if (!refunded) {
                paidUsage.ifPresent(AiDailyLimits.PaidUsage::confirm);
            }
            if (!quotaExceeded) {
                recorder.record(new AiUsageEntry(
                        request.memberId(),
                        request.profile(),
                        model,
                        promptVersion,
                        usage,
                        List.copyOf(usedTools),
                        status,
                        (nanoTime.getAsLong() - started) / 1_000_000,
                        accepted ? question(request.messages()) : null,
                        answer,
                        context.requestedAt()));
            }
        }
    }

    private AiToolExecution execute(String profile, AiToolContext context, AiToolCall call, Set<String> usedTools) {
        Optional<AiTool> tool = registry.find(profile, call.name());
        if (tool.isEmpty()) {
            return failed(call, Map.of("error", "TOOL_NOT_ALLOWED"));
        }
        if (!isJsonObject(call.argumentsJson())) {
            return failed(call, Map.of("error", "INVALID_ARGUMENTS"));
        }
        usedTools.add(call.name());
        try {
            String result = tool.get().execute(context, call.argumentsJson());
            if (result != null) {
                return new AiToolExecution(call.name(), call.argumentsJson(), result, false);
            }
            log.warn("ai tool returned null. profile={} tool={}", profile, call.name());
        } catch (BusinessException e) {
            if (e.getErrorCode().getStatus().is4xxClientError()) {
                String message = Objects.requireNonNullElse(
                        e.getMessage(), e.getErrorCode().getMessage());
                return failed(call, Map.of("error", e.getErrorCode().name(), "message", message));
            }
            log.warn("ai tool failed. profile={} tool={} code={}", profile, call.name(), e.getErrorCode());
        } catch (Exception e) {
            // RuntimeException이 아니어도 잡는다(선언 없이 던진 checked 예외). Error는 잡지 않는다.
            // 메시지에는 인자·데이터가 섞일 수 있어 남기지 않는다.
            log.warn(
                    "ai tool failed. profile={} tool={} cause={}",
                    profile,
                    call.name(),
                    e.getClass().getName());
        }
        return failed(call, Map.of("error", "TOOL_FAILED"));
    }

    private static AiToolExecution failed(AiToolCall call, Map<String, String> error) {
        return new AiToolExecution(call.name(), call.argumentsJson(), JSON.writeValueAsString(error), true);
    }

    private static boolean isJsonObject(String json) {
        try {
            return JSON.readTree(json).isObject();
        } catch (JacksonException e) {
            return false;
        }
    }

    private static String question(List<AiMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof AiMessage.User user) {
                return user.text().isEmpty() ? null : user.text();
            }
        }
        return null;
    }
}
