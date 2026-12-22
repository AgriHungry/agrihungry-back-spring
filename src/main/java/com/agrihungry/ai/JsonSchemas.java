package com.agrihungry.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** 스키마 문자열이 JSON 객체인지 만들 때 확인한다. 하루 한도를 쓰기 전에 코드 오류가 드러나게 한다. */
final class JsonSchemas {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JsonSchemas() {}

    static void requireObject(String json) {
        boolean object = false;
        try {
            object = json != null && JSON.readTree(json).isObject();
        } catch (JacksonException e) {
            // 아래에서 같은 예외로 알린다.
        }
        if (!object) {
            throw new IllegalArgumentException("json schema must be a json object");
        }
    }
}
