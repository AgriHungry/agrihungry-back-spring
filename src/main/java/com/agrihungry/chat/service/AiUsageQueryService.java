package com.agrihungry.chat.service;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.chat.dto.AiUsageResponse;
import com.agrihungry.chat.dto.AiUsageResponse.ProfileUsage;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** AI-3: 설정한 용도마다 사용 가능 여부와 오늘 남은 횟수. 한도 저장소를 읽지 못하면 {@code AI_UNAVAILABLE}. */
@Service
@RequiredArgsConstructor
public class AiUsageQueryService {

    private final AiProperties properties;
    private final AiQuota quota;

    public AiUsageResponse of(long memberId) {
        Map<String, ProfileUsage> profiles = new TreeMap<>();
        properties
                .profiles()
                .forEach((name, profile) -> profiles.put(
                        name,
                        new ProfileUsage(
                                properties.available(name), profile.dailyLimit(), quota.remaining(name, memberId))));
        return new AiUsageResponse(profiles);
    }
}
