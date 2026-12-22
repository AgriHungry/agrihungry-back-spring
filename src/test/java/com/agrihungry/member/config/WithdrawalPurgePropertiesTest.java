package com.agrihungry.member.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WithdrawalPurgePropertiesTest {

    @Test
    @DisplayName("보관 기간은 1일 이상만 받는다")
    void rejectsShortRetention() {
        for (Duration retention : new Duration[] {null, Duration.ZERO, Duration.ofDays(-30), Duration.ofHours(23)}) {
            assertThatThrownBy(() -> new WithdrawalPurgeProperties(retention, 1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("retention");
        }
        assertThat(new WithdrawalPurgeProperties(Duration.ofDays(1), 1).retention())
                .isEqualTo(Duration.ofDays(1));
    }

    @Test
    @DisplayName("한 실행의 회원 수 상한은 1~5000이다")
    void rejectsBatchSizeOutOfRange() {
        for (int size : new int[] {0, 5001}) {
            assertThatThrownBy(() -> new WithdrawalPurgeProperties(Duration.ofDays(30), size))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("batch-size");
        }
    }
}
