package com.agrihungry.ai;

/** 모델에 알려 주는 도구. @param parametersSchema 입력 JSON 스키마(객체) */
public record AiToolDefinition(String name, String description, String parametersSchema) {}
