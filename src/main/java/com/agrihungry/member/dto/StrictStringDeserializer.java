package com.agrihungry.member.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * JSON 문자열만 받는다. 숫자·boolean의 문자열 변환은 거부한다(null은 호출되지 않고 null). 동의 문서 버전과 탈퇴 재인증 값에만 붙이며 전역 JSON 설정은 바꾸지
 * 않는다.
 */
public class StrictStringDeserializer extends ValueDeserializer<String> {

    @Override
    public String deserialize(JsonParser p, DeserializationContext ctxt) {
        if (p.currentToken() == JsonToken.VALUE_STRING) {
            return p.getString();
        }
        return (String) ctxt.handleUnexpectedToken(String.class, p);
    }
}
