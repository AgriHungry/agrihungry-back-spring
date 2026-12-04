package com.agrihungry.member.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * JSON {@code true}/{@code false}만 받는다. {@code "true"}·{@code 1} 같은 문자열·숫자 변환은 거부한다(null은 호출되지 않고 null).
 * 약관·탈퇴 동의 플래그에만 붙이며 전역 JSON 설정은 바꾸지 않는다.
 */
public class StrictBooleanDeserializer extends ValueDeserializer<Boolean> {

    @Override
    public Boolean deserialize(JsonParser p, DeserializationContext ctxt) {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        return (Boolean) ctxt.handleUnexpectedToken(Boolean.class, p);
    }
}
