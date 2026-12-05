package com.agrihungry.notification.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.support.MutableClockConfig;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.notification.mapper.NotificationMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 알림 보관 90일 정리(개발 기준, 2026-12-04 요청자 결정)를 실제 MySQL 8.4로 검증한다. 테스트 프로필은 스케줄러를 끄므로 정리기를 직접 만들어 부른다. 운영 적용은 D25 확인 전이라
 * 검증 범위가 아니다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc // 다른 알림 통합 테스트와 같은 컨텍스트(컨테이너)를 재사용한다
@SpringBootTest
class NotificationRetentionIntegrationTest {

    private static final Duration NINETY_DAYS = Duration.ofDays(90);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NotificationMapper repository;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private MutableClock clock;

    @Autowired
    private ApplicationContext context;

    private final LocalDateTime memberCreated =
            LocalDateTime.now(JpaAuditingConfig.KST).minusYears(1).truncatedTo(ChronoUnit.SECONDS);

    private LocalDateTime now;
    private LocalDateTime cutoff;
    private long alice;
    private long bob;
    private long sourceSeq = 70_000;

    @BeforeEach
    void setUp() {
        clean();
        clock.reset();
        now = LocalDateTime.ofInstant(clock.instant(), JpaAuditingConfig.KST).truncatedTo(ChronoUnit.MICROS);
        cutoff = now.minus(NINETY_DAYS);
        alice = member("ret-alice@example.com", "retalice");
        bob = member("ret-bob@example.com", "retbob");
    }

    @AfterEach
    void clean() {
        for (String table : List.of(
                "notification",
                "comment_mention",
                "comment",
                "post_like",
                "post_daily_view",
                "post_image",
                "post",
                "follow",
                "member_signup_consent",
                "social_account",
                "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("기본 테스트 설정은 정리 빈이 없다(명시적으로 켜야 한다)")
    void disabledByDefault() {
        assertThat(context.getBeanNamesForType(NotificationRetention.class)).isEmpty();
        assertThat(context.getBeanNamesForType(NotificationRetentionScheduler.class))
                .isEmpty();
    }

    @Test
    @DisplayName("경계: 생성 후 90일보다 1µs라도 오래되면 삭제, 정확히 90일·그보다 새로운 알림은 유지. 읽음·삭제 대상·수신자와 무관")
    void boundaryIsExclusiveAtExactlyNinetyDays() {
        long older = insert(alice, bob, cutoff.minusNanos(1_000), null);
        long veryOld = insert(bob, alice, cutoff.minusDays(400), cutoff.minusDays(399));
        long exact = insert(alice, bob, cutoff, null);
        long newer = insert(alice, bob, cutoff.plusNanos(1_000), null);
        long recent = insert(bob, alice, now, now);

        NotificationRetention.Result result = retention(500, 20).purgeExpired();

        assertThat(result.skipped()).isFalse();
        assertThat(result.cutoff()).isEqualTo(cutoff);
        assertThat(result.deleted()).isEqualTo(2);
        assertThat(result.remaining()).isFalse();
        assertThat(ids()).containsExactlyInAnyOrder(exact, newer, recent).doesNotContain(older, veryOld);

        // 같은 기준 시각으로 다시 돌려도 더 지우지 않는다(멱등).
        assertThat(retention(500, 20).purgeExpired(now).deleted()).isZero();
        // 시계가 1µs 지나면 정확히 90일이던 알림이 대상이 된다.
        clock.advance(Duration.ofNanos(1_000));
        assertThat(retention(500, 20).purgeExpired().deleted()).isEqualTo(1);
        assertThat(ids()).containsExactlyInAnyOrder(newer, recent);
    }

    @Test
    @DisplayName("묶음: 묶음 크기씩 오래된 순으로 지우고, 한 실행의 묶음 상한에 걸리면 다음 실행이 이어서 지운다")
    void batchesAcrossRuns() {
        List<Long> expired = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expired.add(insert(alice, bob, cutoff.minusDays(10 - i), null));
        }
        long kept = insert(alice, bob, cutoff.plusSeconds(1), null);

        NotificationRetention.Result first = retention(3, 2).purgeExpired(now);
        assertThat(first.deleted()).isEqualTo(6);
        assertThat(first.batches()).isEqualTo(2);
        assertThat(first.remaining()).isTrue();
        // 가장 오래된 6건이 먼저 지워졌다.
        assertThat(ids()).containsExactlyInAnyOrder(expired.get(6), kept);

        NotificationRetention.Result second = retention(3, 2).purgeExpired(now);
        assertThat(second.deleted()).isEqualTo(1);
        assertThat(second.remaining()).isFalse();
        assertThat(ids()).containsExactly(kept);
    }

    @Test
    @DisplayName("동시 실행: 두 인스턴스가 동시에 정리해도 오류·교착 없이 대상만 정확히 한 번씩 지운다")
    void concurrentRunsAcrossInstances() throws Exception {
        for (int i = 0; i < 60; i++) {
            insert(i % 2 == 0 ? alice : bob, i % 2 == 0 ? bob : alice, cutoff.minusMinutes(60 - i), null);
        }
        List<Long> kept = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            kept.add(insert(alice, bob, cutoff.plusMinutes(i), null));
        }
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<NotificationRetention.Result>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                NotificationRetention instance = retention(4, 100);
                runs.add(pool.submit(() -> {
                    start.await();
                    return instance.purgeExpired(now);
                }));
            }
            start.countDown();
            int deleted = 0;
            for (Future<NotificationRetention.Result> run : runs) {
                NotificationRetention.Result result = run.get(60, TimeUnit.SECONDS);
                assertThat(result.remaining()).isFalse();
                deleted += result.deleted();
            }
            assertThat(deleted).isEqualTo(60);
        } finally {
            pool.shutdownNow();
        }
        assertThat(ids()).containsExactlyInAnyOrderElementsOf(kept);
    }

    @Test
    @DisplayName("장애: 중간 묶음이 실패하면 앞 묶음 삭제는 커밋된 채 남고 예외를 전한다. 다음 실행이 나머지를 지운다")
    void failureKeepsCommittedBatches() {
        for (int i = 0; i < 5; i++) {
            insert(alice, bob, cutoff.minusDays(5 - i), null);
        }
        long kept = insert(alice, bob, now, null);
        // 매퍼(JDK 프록시)는 callRealMethod로 부를 수 없어 실제 빈에 위임하는 대역을 만든다(docs/db/mybatis.md 11.8).
        NotificationMapper failing = mock(NotificationMapper.class, delegatesTo(repository));
        List<Integer> calls = new ArrayList<>();
        doAnswer(invocation -> {
                    calls.add(1);
                    if (calls.size() == 2) {
                        throw new CannotAcquireLockException("simulated lock wait timeout");
                    }
                    return repository.deleteExpired(invocation.getArgument(0), invocation.getArgument(1));
                })
                .when(failing)
                .deleteExpired(any(), any());
        NotificationRetention broken = new NotificationRetention(
                failing, new NotificationRetentionProperties(NINETY_DAYS, Duration.ofHours(1), 2, 10), clock);

        assertThatThrownBy(() -> broken.purgeExpired(now)).isInstanceOf(CannotAcquireLockException.class);
        assertThat(ids()).hasSize(4); // 첫 묶음(2건)만 지워짐

        NotificationRetention.Result retry = broken.purgeExpired(now);
        assertThat(retry.deleted()).isEqualTo(3);
        assertThat(ids()).containsExactly(kept);
    }

    @Test
    @DisplayName("인덱스: idx_notification_created_at_id(created_at, id)가 있고 후보 조회가 그 인덱스만 읽는다(filesort 없음)")
    void candidateQueryUsesCreatedAtIndex() {
        assertThat(jdbc.queryForList(
                        "SELECT COLUMN_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()"
                                + " AND TABLE_NAME = 'notification' AND INDEX_NAME = 'idx_notification_created_at_id'"
                                + " ORDER BY SEQ_IN_INDEX",
                        String.class))
                .containsExactly("created_at", "id");
        for (int i = 0; i < 40; i++) {
            insert(
                    i % 2 == 0 ? alice : bob,
                    i % 2 == 0 ? bob : alice,
                    cutoff.minusDays(20).plusDays(i),
                    null);
        }
        jdbc.execute("ANALYZE TABLE notification");
        Map<String, Object> parameters = Map.of("cutoff", cutoff, "limit", 500);
        // 매퍼가 실제로 실행하는 SQL(? 자리표시자)과 그 순서의 인자.
        BoundSql bound = sqlSessionFactory
                .getConfiguration()
                .getMappedStatement(NotificationMapper.class.getName() + ".expiredIds")
                .getBoundSql(parameters);
        Map<String, Object> plan = jdbc.queryForList(
                        "EXPLAIN " + bound.getSql(),
                        bound.getParameterMappings().stream()
                                .map(mapping -> parameters.get(mapping.getProperty()))
                                .toArray())
                .get(0);
        assertThat(plan.get("key")).isEqualTo("idx_notification_created_at_id");
        assertThat(String.valueOf(plan.get("Extra")))
                .contains("Using index")
                .doesNotContain("filesort")
                .doesNotContain("temporary");
    }

    // =====================================================================================
    // 도우미
    // =====================================================================================

    private NotificationRetention retention(int batchSize, int maxBatches) {
        return new NotificationRetention(
                repository,
                new NotificationRetentionProperties(NINETY_DAYS, Duration.ofHours(1), batchSize, maxBatches),
                clock);
    }

    private List<Long> ids() {
        return jdbc.queryForList("SELECT id FROM notification ORDER BY id", Long.class);
    }

    private long insert(long recipient, long actor, LocalDateTime createdAt, LocalDateTime readAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("recipient_id", recipient);
        row.put("actor_id", actor);
        row.put("type", "FOLLOW");
        row.put("source_type", "FOLLOW");
        row.put("source_id", sourceSeq++);
        row.put("read_at", readAt);
        row.put("created_at", createdAt);
        row.put("updated_at", readAt == null ? createdAt : readAt);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("notification")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }

    private long member(String email, String nickname) {
        Map<String, Object> row = new HashMap<>();
        row.put("email", email);
        row.put("password_hash", "unused");
        row.put("nickname", nickname);
        row.put("role", "USER");
        row.put("status", "ACTIVE");
        row.put("auth_version", 0);
        row.put("created_at", memberCreated);
        row.put("updated_at", memberCreated);
        return new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row)
                .longValue();
    }
}
