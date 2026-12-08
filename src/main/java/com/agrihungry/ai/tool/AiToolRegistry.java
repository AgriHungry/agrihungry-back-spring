package com.agrihungry.ai.tool;

import com.agrihungry.ai.AiToolDefinition;
import com.agrihungry.ai.config.AiProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** 등록된 도구를 이름으로 찾는다. 용도에 허용된 도구만 돌려준다. 이름 중복·잘못된 스키마·설정에 있는데 등록되지 않은 도구는 기동 실패다. */
public class AiToolRegistry {

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    private final AiProperties properties;
    private final Map<String, AiTool> tools = new LinkedHashMap<>();

    public AiToolRegistry(List<AiTool> registered, AiProperties properties) {
        this.properties = properties;
        JsonMapper json = JsonMapper.builder().build();
        for (AiTool tool : registered) {
            if (tool.name() == null || !NAME.matcher(tool.name()).matches()) {
                throw new IllegalStateException("invalid ai tool name: " + tool.name());
            }
            if (tools.put(tool.name(), tool) != null) {
                throw new IllegalStateException("duplicate ai tool name: " + tool.name());
            }
            if (!json.readTree(tool.inputSchema()).isObject()) {
                throw new IllegalStateException("ai tool input schema must be a json object: " + tool.name());
            }
        }
        properties
                .profiles()
                .forEach((profile, settings) -> settings.tools().forEach(name -> {
                    if (!tools.containsKey(name)) {
                        throw new IllegalStateException(
                                "app.ai.profiles." + profile + ".tools에 등록되지 않은 도구가 있습니다: " + name);
                    }
                }));
    }

    /** 이 용도에 허용된 도구. 없는 이름이나 허용되지 않은 이름이면 비어 있다. */
    public Optional<AiTool> find(String profile, String name) {
        return properties.profile(profile).tools().contains(name)
                ? Optional.ofNullable(tools.get(name))
                : Optional.empty();
    }

    /** 이 용도의 도구 정의(설정 순서). */
    public List<AiToolDefinition> definitions(String profile) {
        return properties.profile(profile).tools().stream()
                .map(tools::get)
                .map(tool -> new AiToolDefinition(tool.name(), tool.description(), tool.inputSchema()))
                .toList();
    }
}
