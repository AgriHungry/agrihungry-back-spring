package com.agrihungry.member.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 팔로우 관계 스키마의 무결성·유일성·삭제·집계·정렬 전제를 실제 MySQL(Flyway 적용)로 검증한다. (W23 스키마) */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class FollowSchemaTest {

    private static final String VERSION = "202612010935";
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 2, 9, 0, 0);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private TransactionTemplate tx;

    private final List<Long> createdMembers = new ArrayList<>();

    @BeforeEach
    void clearFollow() {
        jdbc.update("DELETE FROM follow");
    }

    @AfterEach
    void cleanUp() {
        // 관계 행이 남으면 다른 스키마 테스트의 DELETE FROM member가 FK로 실패하므로 반드시 비운다.
        // member는 다른 테스트가 남긴 행(소셜·동의 등)을 건드리지 않도록 이 테스트가 만든 행만 지운다.
        jdbc.update("DELETE FROM follow");
        for (Long id : createdMembers) {
            jdbc.update("DELETE FROM member WHERE id = ?", id);
        }
        createdMembers.clear();
    }

    @Test
    @DisplayName("Flyway 이력에 팔로우 마이그레이션이 W06 member 이후 성공으로 기록된다")
    void flywayHistory_recordsFollowMigration() {
        assertThat(jdbc.queryForObject(
                        "SELECT description FROM flyway_schema_history WHERE version = ? AND success = TRUE",
                        String.class,
                        VERSION))
                .isEqualTo("create follow");
        Integer memberRank = jdbc.queryForObject(
                "SELECT installed_rank FROM flyway_schema_history WHERE version = '202611301000'", Integer.class);
        Integer followRank = jdbc.queryForObject(
                "SELECT installed_rank FROM flyway_schema_history WHERE version = ?", Integer.class, VERSION);
        assertThat(followRank).isGreaterThan(memberRank);
    }

    @Test
    @DisplayName("팔로워·대상은 모두 존재하는 회원이어야 한다")
    void follow_requiresExistingMembers() {
        long member = insertMember("follow-a@example.test", "팔로우A");

        assertThatThrownBy(() -> insertFollow(999_999L, member, T0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_follow_follower_member");
        assertThatThrownBy(() -> insertFollow(member, 999_999L, T0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_follow_followee_member");
        assertThatThrownBy(() -> jdbc.update(
                        "INSERT INTO follow (follower_member_id, followee_member_id, created_at, updated_at)"
                                + " VALUES (NULL, ?, ?, ?)",
                        member,
                        T0,
                        T0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("같은 방향의 중복 팔로우는 거부하고 맞팔로우(역방향)는 별도 관계로 허용한다")
    void follow_uniquePerDirection() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");

        insertFollow(a, b, T0);
        assertThatThrownBy(() -> insertFollow(a, b, T0.plusMinutes(1)))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_follow_follower_member_id_followee_member_id");

        insertFollow(b, a, T0.plusMinutes(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM follow", Integer.class))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("자기 자신은 팔로우할 수 없다")
    void follow_selfRejected() {
        long a = insertMember("follow-a@example.test", "팔로우A");

        assertThatThrownBy(() -> insertFollow(a, a, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_follow_not_self");
        // UPDATE로 자기 팔로우를 만드는 우회도 막힌다.
        long b = insertMember("follow-b@example.test", "팔로우B");
        long follow = insertFollow(a, b, T0);
        assertThatThrownBy(() -> jdbc.update("UPDATE follow SET followee_member_id = ? WHERE id = ?", a, follow))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_follow_not_self");
    }

    @Test
    @DisplayName("팔로우 해제는 행을 물리 삭제하며 다시 팔로우하면 새 관계 행(새 id·생성 시각)이 생긴다")
    void unfollow_hardDelete_thenRefollowCreatesNewRow() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        long first = insertFollow(a, b, T0);

        assertThat(deleteFollow(a, b)).isEqualTo(1);
        // 이미 해제된 관계의 재삭제는 0건 → API는 NOT_FOLLOWING으로 판단할 수 있다.
        assertThat(deleteFollow(a, b)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM follow WHERE id = ?", Integer.class, first))
                .isZero();

        long second = insertFollow(a, b, T0.plusHours(1));
        assertThat(second).isGreaterThan(first);
        assertThat(jdbc.queryForObject("SELECT created_at FROM follow WHERE id = ?", LocalDateTime.class, second))
                .isEqualTo(T0.plusHours(1));
    }

    @Test
    @DisplayName("관계 행이 남아 있으면 회원 물리 삭제는 거부되고 관계가 조용히 사라지지 않는다")
    void memberPhysicalDelete_blockedWhileRelationExists() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        insertFollow(a, b, T0);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM member WHERE id = ?", a))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_follow_follower_member");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM member WHERE id = ?", b))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_follow_followee_member");
        assertThatThrownBy(() -> jdbc.update("UPDATE member SET id = 999999 WHERE id = ?", b))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM follow", Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("탈퇴 트랜잭션이 양방향 관계를 지우면 D32 팔로워·팔로잉 수에서 함께 빠진다")
    void withdrawal_deletesBothDirections_andCountsFollow() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        long c = insertMember("follow-c@example.test", "팔로우C");
        insertFollow(a, b, T0);
        insertFollow(c, b, T0.plusMinutes(1));
        insertFollow(b, a, T0.plusMinutes(2));
        insertFollow(b, c, T0.plusMinutes(3));

        assertThat(followerCount(b)).isEqualTo(2);
        assertThat(followingCount(b)).isEqualTo(2);
        assertThat(followerCount(a)).isEqualTo(1);

        // M-6: 회원 비활성화와 관계 삭제를 한 트랜잭션으로 커밋한다.
        tx.executeWithoutResult(status -> {
            jdbc.update(
                    "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ?, updated_at = ? WHERE id = ?",
                    T0.plusDays(1),
                    T0.plusDays(1),
                    a);
            jdbc.update("DELETE FROM follow WHERE follower_member_id = ? OR followee_member_id = ?", a, a);
        });

        assertThat(followerCount(b)).isEqualTo(1);
        assertThat(followingCount(b)).isEqualTo(1);
        assertThat(followerCount(a)).isZero();
        assertThat(followingCount(a)).isZero();
        // 탈퇴 회원 행은 남아 있어 member 정리는 별개다(soft delete).
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, a))
                .isEqualTo("WITHDRAWN");
    }

    @Test
    @DisplayName("탈퇴 트랜잭션이 롤백되면 관계와 활성 상태가 모두 유지된다")
    void withdrawal_rollback_keepsRelations() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        insertFollow(a, b, T0);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    jdbc.update("DELETE FROM follow WHERE follower_member_id = ? OR followee_member_id = ?", a, a);
                    jdbc.update(
                            "UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ?, updated_at = ? WHERE id = ?",
                            T0.plusDays(1),
                            T0.plusDays(1),
                            a);
                    throw new IllegalStateException("탈퇴 처리 중 실패");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(followerCount(b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM member WHERE id = ?", String.class, a))
                .isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("같은 관계를 동시에 생성하면 한 건만 커밋되고 다른 쪽은 중복 키로 실패한다")
    void concurrentFollow_onlyOneCommits() throws Exception {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        String sql = "INSERT INTO follow (follower_member_id, followee_member_id, created_at, updated_at)"
                + " VALUES (?, ?, ?, ?)";

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (Connection first = dataSource.getConnection();
                Connection second = dataSource.getConnection()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            executeInsert(first, sql, a, b);

            // 두 번째 트랜잭션은 첫 트랜잭션의 UNIQUE 키 잠금에 막혀 기다린다.
            CompletableFuture<Integer> blocked = CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            return executeInsert(second, sql, a, b);
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    },
                    executor);
            TimeUnit.MILLISECONDS.sleep(300);
            assertThat(blocked).isNotDone();

            first.commit();

            assertThatThrownBy(() -> blocked.get(10, TimeUnit.SECONDS))
                    .rootCause()
                    .isInstanceOf(SQLException.class)
                    .satisfies(
                            e -> assertThat(((SQLException) e).getErrorCode()).isEqualTo(1062));
            second.rollback();
        } finally {
            executor.shutdownNow();
        }

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM follow WHERE follower_member_id = ? AND followee_member_id = ?",
                        Integer.class,
                        a,
                        b))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("목록은 관계 생성 순서(created_at DESC, id DESC)로 안정 정렬되고 같은 시각은 id로 구분된다")
    void listOrder_stableByCreatedAtThenId() {
        long target = insertMember("follow-t@example.test", "팔로우대상");
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        long c = insertMember("follow-c@example.test", "팔로우C");
        long fa = insertFollow(a, target, T0);
        long fb = insertFollow(b, target, T0.plusMinutes(5));
        long fc = insertFollow(c, target, T0.plusMinutes(5)); // fb와 같은 시각

        List<Long> ordered = jdbc.queryForList(
                "SELECT id FROM follow WHERE followee_member_id = ? ORDER BY created_at DESC, id DESC",
                Long.class,
                target);
        assertThat(ordered).containsExactly(fc, fb, fa);

        // 마지막 항목 (created_at, id) 뒤에서 이어 읽는 키셋 조건이 중복·누락 없이 나머지를 돌려준다.
        List<Long> afterFirst = jdbc.queryForList(
                "SELECT id FROM follow WHERE followee_member_id = ? AND (created_at, id) < (?, ?)"
                        + " ORDER BY created_at DESC, id DESC",
                Long.class,
                target,
                T0.plusMinutes(5),
                fc);
        assertThat(afterFirst).containsExactly(fb, fa);
    }

    @Test
    @DisplayName("인덱스는 유일 키와 팔로워·팔로잉 목록용 (회원, created_at, id) 두 개뿐이며 FK가 별도 인덱스를 만들지 않는다")
    void indexes_matchListAndCountAccessPaths() {
        List<String> indexColumns = jdbc.queryForList(
                "SELECT CONCAT(INDEX_NAME, ':', GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX))"
                        + " FROM information_schema.STATISTICS"
                        + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'follow'"
                        + " GROUP BY INDEX_NAME ORDER BY INDEX_NAME",
                String.class);
        assertThat(indexColumns)
                .containsExactly(
                        "idx_follow_followee_member_id_created_at_id:followee_member_id,created_at,id",
                        "idx_follow_follower_member_id_created_at_id:follower_member_id,created_at,id",
                        "PRIMARY:id",
                        "uk_follow_follower_member_id_followee_member_id:follower_member_id,followee_member_id");

        // FK에 참조 동작(CASCADE·SET NULL)이 없어야 관계가 조용히 사라지거나 바뀌지 않는다.
        List<String> rules = jdbc.queryForList(
                "SELECT CONCAT(CONSTRAINT_NAME, ':', DELETE_RULE, ':', UPDATE_RULE)"
                        + " FROM information_schema.REFERENTIAL_CONSTRAINTS"
                        + " WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'follow' ORDER BY CONSTRAINT_NAME",
                String.class);
        assertThat(rules)
                .containsExactly(
                        "fk_follow_followee_member:NO ACTION:NO ACTION",
                        "fk_follow_follower_member:NO ACTION:NO ACTION");
    }

    @Test
    @DisplayName("관계 시각은 KST 벽시계 값과 마이크로초 정밀도를 그대로 보존한다")
    void createdAt_preservesKstMicros() {
        long a = insertMember("follow-a@example.test", "팔로우A");
        long b = insertMember("follow-b@example.test", "팔로우B");
        LocalDateTime at = LocalDateTime.of(2026, 12, 2, 23, 59, 59, 123_456_000);
        long follow = insertFollow(a, b, at);

        assertThat(jdbc.queryForObject("SELECT created_at FROM follow WHERE id = ?", LocalDateTime.class, follow))
                .isEqualTo(at);
    }

    private long followerCount(long memberId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM follow WHERE followee_member_id = ?", Long.class, memberId);
    }

    private long followingCount(long memberId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM follow WHERE follower_member_id = ?", Long.class, memberId);
    }

    private int deleteFollow(long follower, long followee) {
        return jdbc.update(
                "DELETE FROM follow WHERE follower_member_id = ? AND followee_member_id = ?", follower, followee);
    }

    private static int executeInsert(Connection connection, String sql, long follower, long followee)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, follower);
            ps.setLong(2, followee);
            ps.setObject(3, T0);
            ps.setObject(4, T0);
            return ps.executeUpdate();
        }
    }

    private long insertMember(String email, String nickname) {
        long id = insertReturningId(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', ?, ?)",
                email,
                nickname,
                T0,
                T0);
        createdMembers.add(id);
        return id;
    }

    private long insertFollow(long follower, long followee, LocalDateTime createdAt) {
        return insertReturningId(
                "INSERT INTO follow (follower_member_id, followee_member_id, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?)",
                follower,
                followee,
                createdAt,
                createdAt);
    }

    private long insertReturningId(String sql, Object... args) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    for (int i = 0; i < args.length; i++) {
                        ps.setObject(i + 1, args[i]);
                    }
                    return ps;
                },
                keyHolder);
        return keyHolder.getKey().longValue();
    }
}
