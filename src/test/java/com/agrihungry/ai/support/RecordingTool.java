package com.agrihungry.ai.support;

import com.agrihungry.ai.tool.AiTool;
import com.agrihungry.ai.tool.AiToolContext;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 받은 문맥·인자를 기억하는 테스트 도구. */
public final class RecordingTool implements AiTool {

    public record Call(AiToolContext context, String argumentsJson) {}

    public final List<Call> calls = new ArrayList<>();
    public Function<String, String> behavior = arguments -> "{\"ok\":true}";
    private final String name;

    public RecordingTool(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String description() {
        return "테스트 도구";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"properties\":{\"item\":{\"type\":\"string\"}}}";
    }

    @Override
    public String execute(AiToolContext context, String argumentsJson) {
        calls.add(new Call(context, argumentsJson));
        return behavior.apply(argumentsJson);
    }
}
