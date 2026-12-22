package com.agrihungry.chat.service;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.quota.AiDailyLimits;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.chat.dto.AiUsageResponse;
import com.agrihungry.chat.dto.AiUsageResponse.ProfileUsage;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** AI-3: 설정한 용도마다 사용 가능 여부와 오늘 남은 횟수. 한도 저장소를 읽지 못하면 {@code AI_UNAVAILABLE}. */
@Service
public class AiUsageQueryService {

    private final AiProperties properties;
    private final AiQuota quota;
    private final AiDailyLimits limits;

    @Autowired
    public AiUsageQueryService(AiProperties properties, AiQuota quota, AiDailyLimits limits) {
        this.properties = properties;
        this.quota = quota;
        this.limits = limits;
    }

    /** 모든 회원의 한도가 설정값인 구성. */
    AiUsageQueryService(AiProperties properties, AiQuota quota) {
        this(
                properties,
                quota,
                (profile, memberId) -> properties.profile(profile).dailyLimit());
    }

    public AiUsageResponse of(long memberId) {
        Map<String, ProfileUsage> profiles = new TreeMap<>();
        properties
                .profiles()
                .forEach((name, profile) -> profiles.put(
                        name,
                        new ProfileUsage(
                                properties.available(name),
                                limits.dailyLimit(name, memberId),
                                quota.remaining(name, memberId))));
        return new AiUsageResponse(profiles);
    }
}
