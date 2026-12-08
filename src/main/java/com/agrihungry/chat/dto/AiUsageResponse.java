package com.agrihungry.chat.dto;

import java.util.Map;

/** AI-3 응답. 키는 용도 이름({@code price-chat}, {@code crop-coaching}). */
public record AiUsageResponse(Map<String, ProfileUsage> profiles) {

    /**
     * @param available 지금 부를 수 있는가(전체 스위치·용도 스위치·키)
     * @param remaining 오늘(Asia/Seoul) 남은 질문 수
     */
    public record ProfileUsage(boolean available, int dailyLimit, int remaining) {}
}
