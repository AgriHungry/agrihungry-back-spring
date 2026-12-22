package com.agrihungry.ai.prompt;

/** @param id 사용량 기록에 남기는 파일 이름과 버전({@code <name>.v<version>}) */
public record AiPrompt(String id, String text) {}
