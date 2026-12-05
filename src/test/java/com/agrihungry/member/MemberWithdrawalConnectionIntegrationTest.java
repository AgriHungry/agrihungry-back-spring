package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mapper.SessionCleanupMapper;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.image.storage.ImageStorageException;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper;
import com.agrihungry.member.service.MemberWithdrawalService;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 탈퇴({@link MemberWithdrawalService}, 실제 트랜잭션 없이 동기화만 켜진 {@code NEVER} 범위)의 커밋 뒤 정리가 한 스레드에서 풀 커넥션을 몇 개 잡는지 실제 Hikari 풀로 본다.
 * 동기화 범위에서 트랜잭션 밖의 매퍼 호출은 커넥션을 범위가 끝날 때까지 붙잡는다({@code docs/db/mybatis.md} 9.1).
 *
 * <p>각 지점의 값은 그 시점의 풀 활성 커넥션 수다. 이 테스트 스레드 말고 풀을 쓰는 작업은 없다(스케줄러 꺼짐).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@SpringBootTest(
        properties = {"spring.datasource.hikari.maximum-pool-size=3", "spring.datasource.hikari.connection-timeout=3000"
        })
class MemberWithdrawalConnectionIntegrationTest {

    private static final int POOL_SIZE = 3;

    @Autowired
    private MemberWithdrawalService withdrawals;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private RecordingImageStorage storage;

    @MockitoSpyBean
    private AuthSessionStore sessions;

    @MockitoSpyBean
    private SessionCleanupMapper sessionQueue;

    @MockitoSpyBean
    private ProfileImageCleanupMapper imageQueue;

    /** 지점 이름 = 활성 커넥션 수. 호출 순서대로 쌓인다. */
    private final List<String> observed = new ArrayList<>();

    private long alice;
    private String key;

    @BeforeEach
    void setUp() {
        clean();
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        LocalDateTime base = LocalDateTime.of(2026, 11, 20, 9, 0);
        alice = new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns("email", "nickname", "role", "status", "auth_version", "created_at", "updated_at")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(Map.of(
                        "email", "alice@example.com",
                        "nickname", "alice1",
                        "role", "USER",
                        "status", "ACTIVE",
                        "auth_version", 0,
                        "created_at", base,
                        "updated_at", base))
                .longValue();
        key = "profile-images/" + alice + "/a.png";
        storage.put(key, new byte[] {1}, "image/png");
        jdbc.update(
                "UPDATE member SET profile_image_key = ?, profile_image_url = ? WHERE id = ?",
                key,
                "https://img.example.test/" + key,
                alice);
    }

    @AfterEach
    void clean() {
        reset(storage, sessions, sessionQueue, imageQueue);
        storage.reset();
        for (String table : List.of("profile_image_cleanup", "auth_session_cleanup", "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("커밋 뒤 정리: 어느 지점에서도 커넥션은 최대 1개이고 Redis·저장소 호출 동안에는 잡지 않는다")
    void cleanupHoldsAtMostOneConnection() {
        observeCleanup();

        withdrawals.withdraw(alice);

        System.out.println("[connections] success " + observed);
        assertThat(observed)
                .containsExactly(
                        "session.lockDue=1",
                        "session.isActiveMember=1",
                        "redis.purge=0",
                        "session.delete=1",
                        "image.lockDue=1",
                        "image.isReferenced=1",
                        "storage.delete=0",
                        "image.delete=1");
        assertCleaned();
    }

    @Test
    @DisplayName("커밋 뒤 정리 실패: 실패 기록 뒤에도 커넥션은 최대 1개이고 두 항목은 대기열에 남는다")
    void failedCleanupHoldsAtMostOneConnection() {
        observeCleanup();
        doAnswer(invocation -> {
                    observe("redis.purge");
                    throw new IllegalStateException("injected redis failure");
                })
                .when(sessions)
                .purgeMember(anyLong(), anyInt());
        doThrow(new ImageStorageException("injected delete failure"))
                .when(storage)
                .delete(anyString());

        withdrawals.withdraw(alice);

        System.out.println("[connections] failure " + observed);
        assertThat(observed)
                .containsExactly(
                        "session.lockDue=1",
                        "session.isActiveMember=1",
                        "redis.purge=0",
                        "session.recordFailure=1",
                        "image.lockDue=1",
                        "image.isReferenced=1",
                        "image.recordFailure=1");
        assertThat(count("SELECT COUNT(*) FROM auth_session_cleanup WHERE last_error IS NOT NULL"))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM profile_image_cleanup WHERE last_error IS NOT NULL"))
                .isOne();
    }

    @Test
    @DisplayName("풀에 커넥션이 하나만 남아도 탈퇴와 커밋 뒤 두 정리가 모두 끝난다")
    void cleanupCompletesWithOneFreeConnection() throws SQLException {
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 0; i < POOL_SIZE - 1; i++) {
                held.add(dataSource.getConnection());
            }
            withdrawals.withdraw(alice);
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        assertCleaned();
    }

    private void assertCleaned() {
        assertThat(count("SELECT COUNT(*) FROM member WHERE id = ? AND status = 'WITHDRAWN'", alice))
                .isOne();
        assertThat(storage.deleted).containsExactly(key);
        assertThat(count("SELECT COUNT(*) FROM auth_session_cleanup")).isZero();
        assertThat(count("SELECT COUNT(*) FROM profile_image_cleanup")).isZero();
        assertThat(activeConnections()).isZero();
    }

    /** DB 지점은 문장을 실행한 뒤(그 호출이 커넥션을 잡은 상태), 외부 호출 지점은 호출 직전에 센다. */
    private void observeCleanup() {
        doAnswer(after("session.lockDue")).when(sessionQueue).lockDue(anyLong(), any());
        doAnswer(after("session.isActiveMember")).when(sessionQueue).isActiveMember(anyLong());
        doAnswer(after("session.delete")).when(sessionQueue).delete(anyLong());
        doAnswer(after("session.recordFailure")).when(sessionQueue).recordFailure(anyLong(), anyString(), any());
        doAnswer(after("image.lockDue")).when(imageQueue).lockDue(anyString(), any());
        doAnswer(after("image.isReferenced")).when(imageQueue).isReferenced(anyLong(), anyString());
        doAnswer(after("image.delete")).when(imageQueue).delete(anyLong());
        doAnswer(after("image.recordFailure")).when(imageQueue).recordFailure(anyLong(), anyString(), any());
        doAnswer(before("redis.purge")).when(sessions).purgeMember(anyLong(), anyInt());
        doAnswer(before("storage.delete")).when(storage).delete(anyString());
    }

    private org.mockito.stubbing.Answer<Object> after(String point) {
        return invocation -> {
            Object result = proceed(invocation);
            observe(point);
            return result;
        };
    }

    private org.mockito.stubbing.Answer<Object> before(String point) {
        return invocation -> {
            observe(point);
            return proceed(invocation);
        };
    }

    /** 매퍼 spy(JDK 프록시)는 {@code callRealMethod()}를 쓸 수 없다({@code docs/db/mybatis.md} 11.8). */
    private static Object proceed(InvocationOnMock invocation) throws Throwable {
        return mockingDetails(invocation.getMock())
                .getMockCreationSettings()
                .getDefaultAnswer()
                .answer(invocation);
    }

    private void observe(String point) {
        observed.add(point + "=" + activeConnections());
    }

    private int activeConnections() {
        try {
            return dataSource
                    .unwrap(HikariDataSource.class)
                    .getHikariPoolMXBean()
                    .getActiveConnections();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }
}
