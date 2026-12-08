package com.agrihungry.ai;

/**
 * 모델에 알려 주는 도구.
 *
 * @param parametersSchema 입력 JSON 스키마(객체). 객체가 아니면 만들 때 {@link IllegalArgumentException}
 */
public record AiToolDefinition(String name, String description, String parametersSchema) {

    public AiToolDefinition {
        JsonSchemas.requireObject(parametersSchema);
    }
}
