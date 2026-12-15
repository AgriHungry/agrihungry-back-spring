package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.config.WithdrawalPurgeProperties;
import com.agrihungry.member.service.WithdrawnMemberPurge;
import com.agrihungry.member.service.WithdrawnMemberPurgeScheduler;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 기본 설정(정리 꺼짐, SCRUM-143)에서는 정리 빈과 예약 작업이 없어 탈퇴한 지 오래된 회원이 그대로다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class WithdrawnMemberPurgeDisabledIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ScheduledTaskHolder scheduledTasks;

    @Autowired
    private WithdrawalPurgeProperties properties;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM member");
    }

    @Test
    @DisplayName("기본 꺼짐: 작업·스케줄러 빈과 예약 작업이 없고 오래된 탈퇴 회원은 바뀌지 않는다")
    void disabledByDefault() {
        LocalDateTime old = LocalDateTime.of(2020, 1, 1, 0, 0);
        jdbc.update(
                "INSERT INTO member (email, nickname, role, status, auth_version, withdrawn_at, created_at, updated_at)"
                        + " VALUES ('old@example.com', 'olduser', 'USER', 'WITHDRAWN', 0, ?, ?, ?)",
                old,
                old,
                old);

        assertThat(context.getBeanNamesForType(WithdrawnMemberPurge.class)).isEmpty();
        assertThat(context.getBeanNamesForType(WithdrawnMemberPurgeScheduler.class))
                .isEmpty();
        assertThat(scheduledTasks.getScheduledTasks())
                .noneMatch(task -> task.toString().contains("WithdrawnMemberPurge"));
        assertThat(properties.retention()).isEqualTo(Duration.ofDays(30));
        assertThat(jdbc.queryForMap("SELECT email, nickname, purged_at FROM member"))
                .containsEntry("email", "old@example.com")
                .containsEntry("nickname", "olduser")
                .containsEntry("purged_at", null);
    }
}
