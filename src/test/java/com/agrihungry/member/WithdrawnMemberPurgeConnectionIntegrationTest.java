package com.agrihungry.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.member.ProfileImageApiIntegrationTest.RecordingImageStorage;
import com.agrihungry.member.mapper.MemberPurgeMapper;
import com.agrihungry.member.mapper.ProfileImageCleanupMapper;
import com.agrihungry.member.service.WithdrawnMemberPurge;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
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
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 개인정보 정리({@link WithdrawnMemberPurge}, 실제 트랜잭션 없이 동기화만 켜진 {@code NEVER} 범위)가 한 스레드에서 풀 커넥션을 몇 개 잡는지 실제 Hikari 풀로 본다.
 * 동기화 범위에서 트랜잭션 밖의 매퍼 호출은 커넥션을 범위가 끝날 때까지 붙잡는다({@code docs/db/mybatis.md} 9.1).
 *
 * <p>각 지점의 값은 그 시점의 풀 활성 커넥션 수다. 이 테스트 스레드 말고 풀을 쓰는 작업은 없다(스케줄은 1월 1일 0시 cron).
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, ProfileImageApiIntegrationTest.StorageConfig.class})
@ActiveProfiles("test")
@SpringBootTest(
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.connection-timeout=3000",
            "app.member.withdrawal-purge.enabled=true",
            "app.member.withdrawal-purge.cron=0 0 0 1 1 *"
        })
class WithdrawnMemberPurgeConnectionIntegrationTest {

    private static final int POOL_SIZE = 3;

    @Autowired
    private WithdrawnMemberPurge purge;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Clock clock;

    @MockitoSpyBean
    private RecordingImageStorage storage;

    @MockitoSpyBean
    private MemberPurgeMapper mapper;

    @MockitoSpyBean
    private ProfileImageCleanupMapper imageQueue;

    /** 지점 이름 = 활성 커넥션 수. 호출 순서대로 쌓인다. */
    private final List<String> observed = new ArrayList<>();

    private long alice;
    private long bob;

    @BeforeEach
    void setUp() {
        clean();
        // 키가 남은 탈퇴 회원 둘: 회원마다 트랜잭션 뒤에 deleteNow까지 지나간다.
        alice = expiredMember("alice1", 32);
        bob = expiredMember("bob222", 31);
    }

    @AfterEach
    void clean() {
        reset(storage, mapper, imageQueue);
        storage.reset();
        for (String table : List.of("profile_image_cleanup", "member")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @DisplayName("정리 실행: 어느 지점에서도 커넥션은 최대 1개이고 저장소 삭제 동안에는 잡지 않는다")
    void purgeHoldsAtMostOneConnection() {
        observePurge();

        WithdrawnMemberPurge.Result result = purge.purgeDue();

        System.out.println("[connections] purge " + observed);
        List<String> perMember = List.of(
                "member.lockDue=1",
                "member.anonymize=1",
                "image.lockDue=1",
                "image.isReferenced=1",
                "storage.delete=0",
                "image.delete=1");
        List<String> expected = new ArrayList<>(List.of("member.selectDueIds=1"));
        expected.addAll(perMember);
        expected.addAll(perMember);
        assertThat(observed).containsExactlyElementsOf(expected);
        assertPurged(result);
    }

    @Test
    @DisplayName("풀에 커넥션이 하나만 남아도 정리와 객체 삭제가 모두 끝난다")
    void purgeCompletesWithOneFreeConnection() throws SQLException {
        List<Connection> held = new ArrayList<>();
        WithdrawnMemberPurge.Result result;
        try {
            for (int i = 0; i < POOL_SIZE - 1; i++) {
                held.add(dataSource.getConnection());
            }
            result = purge.purgeDue();
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        assertPurged(result);
    }

    private long expiredMember(String nickname, int daysAgo) {
        LocalDateTime withdrawnAt = LocalDateTime.now(clock).minusDays(daysAgo);
        long id = new SimpleJdbcInsert(jdbc)
                .withTableName("member")
                .usingColumns(
                        "email",
                        "nickname",
                        "role",
                        "status",
                        "auth_version",
                        "created_at",
                        "updated_at",
                        "withdrawn_at")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(Map.of(
                        "email",
                        nickname + "@example.com",
                        "nickname",
                        nickname,
                        "role",
                        "USER",
                        "status",
                        "WITHDRAWN",
                        "auth_version",
                        0,
                        "created_at",
                        withdrawnAt,
                        "updated_at",
                        withdrawnAt,
                        "withdrawn_at",
                        withdrawnAt))
                .longValue();
        String key = key(id);
        storage.put(key, new byte[] {1}, "image/png");
        jdbc.update("UPDATE member SET profile_image_key = ? WHERE id = ?", key, id);
        return id;
    }

    private static String key(long memberId) {
        return "profile-images/" + memberId + "/a.png";
    }

    private void assertPurged(WithdrawnMemberPurge.Result result) {
        assertThat(result.purged()).containsExactly(alice, bob);
        assertThat(result.failed()).isEmpty();
        assertThat(storage.deleted).containsExactly(key(alice), key(bob));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM profile_image_cleanup", Long.class))
                .isZero();
        assertThat(activeConnections()).isZero();
    }

    /** DB 지점은 문장을 실행한 뒤(그 호출이 커넥션을 잡은 상태), 외부 호출 지점은 호출 직전에 센다. */
    private void observePurge() {
        doAnswer(after("member.selectDueIds")).when(mapper).selectDueIds(any(), anyInt());
        doAnswer(after("member.lockDue")).when(mapper).lockDue(anyLong(), any());
        doAnswer(after("member.anonymize")).when(mapper).anonymizeMember(anyLong(), anyString(), any());
        doAnswer(after("image.lockDue")).when(imageQueue).lockDue(anyString(), any());
        doAnswer(after("image.isReferenced")).when(imageQueue).isReferenced(anyLong(), anyString());
        doAnswer(after("image.delete")).when(imageQueue).delete(anyLong());
        doAnswer(invocation -> {
                    observe("storage.delete");
                    return proceed(invocation);
                })
                .when(storage)
                .delete(anyString());
    }

    private Answer<Object> after(String point) {
        return invocation -> {
            Object result = proceed(invocation);
            observe(point);
            return result;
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
}
