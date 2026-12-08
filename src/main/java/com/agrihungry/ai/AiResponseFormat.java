package com.agrihungry.ai;

/**
 * 답을 JSON 스키마에 맞게 요청한다(strict). OpenAI strict 규칙상 모든 객체에 {@code "additionalProperties": false}를 두고 모든 속성을 {@code required}에
 * 적는다. 받은 답은 호출자가 다시 검증한다.
 *
 * @param name 스키마 이름({@code [a-zA-Z0-9_-]{1,64}})
 * @param jsonSchema JSON 스키마(객체). 객체가 아니면 만들 때 {@link IllegalArgumentException}
 */
public record AiResponseFormat(String name, String jsonSchema) {

    public AiResponseFormat {
        JsonSchemas.requireObject(jsonSchema);
    }
}
