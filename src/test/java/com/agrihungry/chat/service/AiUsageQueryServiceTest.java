package com.agrihungry.chat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.agrihungry.ai.config.AiProperties;
import com.agrihungry.ai.quota.AiQuota;
import com.agrihungry.chat.dto.AiUsageResponse.ProfileUsage;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AiUsageQueryServiceTest {

    private final AiQuota quota = mock(AiQuota.class);

    @Test
    @DisplayName("available은 전체 스위치·용도 스위치·키가 모두 있을 때만 참이고 남은 횟수는 그대로 준다")
    void availability() {
        when(quota.remaining("price-chat", 7L)).thenReturn(12);
        when(quota.remaining("crop-coaching", 7L)).thenReturn(0);

        for (boolean global : new boolean[] {true, false}) {
            for (boolean profile : new boolean[] {true, false}) {
                for (String key : new String[] {"k", ""}) {
                    var profiles = new AiUsageQueryService(properties(global, profile, key), quota)
                            .of(7L)
                            .profiles();
                    boolean chat = global && profile && !key.isEmpty();
                    assertThat(profiles)
                            .as("global=%s profile=%s key=%s", global, profile, !key.isEmpty())
                            .containsOnly(
                                    Map.entry("price-chat", new ProfileUsage(chat, 30, 12)),
                                    // 용도 스위치가 꺼진 용도
                                    Map.entry("crop-coaching", new ProfileUsage(false, 10, 0)));
                }
            }
        }
    }

    @Test
    @DisplayName("한도 저장소를 읽지 못하면 AI_UNAVAILABLE")
    void quotaStoreDown() {
        when(quota.remaining(anyString(), eq(7L))).thenThrow(new BusinessException(ErrorCode.AI_UNAVAILABLE));

        assertThatThrownBy(() -> new AiUsageQueryService(properties(true, true, "k"), quota).of(7L))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE));
    }

    private static AiProperties properties(boolean enabled, boolean chatEnabled, String key) {
        return new AiProperties(
                enabled,
                new AiProperties.Provider(null, key, Duration.ofSeconds(1), Duration.ofSeconds(1), 0),
                3,
                Duration.ofSeconds(45),
                Map.of(
                        "price-chat", new AiProperties.Profile(chatEnabled, "m", 800, 30, null, null),
                        "crop-coaching", new AiProperties.Profile(false, "m", 800, 10, null, null)),
                new AiProperties.UsageLog(Duration.ofDays(30), false, Duration.ofHours(1)));
    }
}
