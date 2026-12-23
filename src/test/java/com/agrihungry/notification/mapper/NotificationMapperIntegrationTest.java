package com.agrihungry.notification.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper.InsertRow;
import com.agrihungry.notification.mapper.NotificationMapper.NewNotification;
import com.agrihungry.notification.mapper.NotificationMapper.RawNotificationRow;
import java.lang.reflect.Method;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 알림 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며 끝나면 되돌린다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class NotificationMapperIntegrationTest {

    private static final long UNKNOWN = 999_999;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);
    private static final LocalDateTime MICRO_LATER = AT.plusNanos(1_000);

    @Autowired
    private NotificationMapper notifications;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NamedParameterJdbcTemplate named;

    private long alice;
    private long bob;
    private long carol;
    private long gone;
    private long post;
    private long comment;
    private long sourceSeq = 5_000;

    @BeforeEach
    void setUp() {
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
        alice = member("n-alice", "ACTIVE");
        bob = member("n-bob", "ACTIVE");
        carol = member("n-carol", "ACTIVE");
        gone = member("n-gone", "WITHDRAWN");
        post = post(alice);
        comment = comment(post, bob);
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        assertThat(Arrays.stream(NotificationMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isDefault() && !method.isSynthetic()))
                .extracting(Method::getName)
                .hasSize(11)
                .allSatisfy(name -> assertThat(sqlSessionFactory
                                .getConfiguration()
                                .hasStatement(NotificationMapper.class.getName() + "." + name))
                        .as(name)
                        .isTrue());
    }

    @Test
    @DisplayName("결과 없음: 목록은 빈 목록, Optional은 빈 값, 수·영향 행 수는 0, 빈 입력은 아무것도 하지 않는다")
    void noResult() {
        assertThat(notifications.activeFollowerIds(UNKNOWN)).isEmpty();
        assertThat(notifications.activePostAuthorId(UNKNOWN)).isEmpty();
        assertThat(notifications.countUnread(UNKNOWN)).isZero();
        assertThat(notifications.selectOwned(alice, UNKNOWN)).isEmpty();
        assertThat(notifications.selectPage(alice, null, null, 21)).isEmpty();
        assertThat(notifications.expiredIds(AT, 500)).isEmpty();
        assertThat(notifications.markRead(alice, UNKNOWN, AT)).isZero();
        assertThat(notifications.markAllRead(alice, AT)).isZero();
        assertThat(notifications.deleteExpired(List.of(), AT)).isZero();
        assertThat(notifications.deleteExpired(List.of(UNKNOWN), AT)).isZero();
        notifications.insertAll(List.of(), AT);
        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("수신자: 활성 팔로워만 ID 오름차순, 게시글 작성자는 활성일 때만(게시글 삭제 여부는 보지 않는다)")
    void recipients() {
        follow(carol, alice);
        follow(gone, alice);
        follow(bob, alice);
        follow(alice, bob);

        assertThat(notifications.activeFollowerIds(alice)).containsExactly(bob, carol);
        assertThat(notifications.activePostAuthorId(post)).contains(alice);
        jdbc.update("UPDATE post SET deleted_at = ? WHERE id = ?", AT, post);
        assertThat(notifications.activePostAuthorId(post)).contains(alice);
        assertThat(notifications.activePostAuthorId(post(gone))).isEmpty();
    }

    @Test
    @DisplayName("여러 행 삽입: 입력 순서대로 저장되고 종류별 원천·NULL target·마이크로초가 그대로이며 미읽음이다")
    void insertAll() {
        notifications.insertAll(
                List.of(
                        new NewNotification(bob, alice, NotificationType.FOLLOW, 77L, null, null),
                        new NewNotification(carol, alice, NotificationType.FOLLOWING_POST, post, post, null),
                        new NewNotification(alice, bob, NotificationType.COMMENT, comment, post, comment),
                        new NewNotification(carol, bob, NotificationType.MENTION, comment, post, comment)),
                AT);

        assertThat(jdbc.queryForList(
                        "SELECT CONCAT_WS('|', recipient_id, actor_id, type, source_type, source_id,"
                                + " IFNULL(post_id, 'null'), IFNULL(comment_id, 'null')) FROM notification ORDER BY id",
                        String.class))
                .containsExactly(
                        row(bob, alice, "FOLLOW", "FOLLOW", 77, "null", "null"),
                        row(carol, alice, "FOLLOWING_POST", "POST", post, post, "null"),
                        row(alice, bob, "COMMENT", "COMMENT", comment, post, comment),
                        row(carol, bob, "MENTION", "COMMENT", comment, post, comment));
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM notification WHERE created_at = ? AND updated_at = ? AND read_at IS NULL",
                        Long.class,
                        AT,
                        AT))
                .isEqualTo(4);
    }

    @Test
    @DisplayName("중복 키: DuplicateKeyException, 같은 문장의 행은 하나도 들어가지 않는다")
    void duplicateKey() {
        NewNotification first = new NewNotification(bob, alice, NotificationType.FOLLOW, 1L, null, null);
        NewNotification after = new NewNotification(carol, alice, NotificationType.FOLLOW, 1L, null, null);

        assertThatThrownBy(() -> notifications.insertAll(List.of(first, first, after), AT))
                .isExactlyInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_notification_source_recipient");
        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("정확히 500건은 빈 문장 없이 한 문장으로 입력 순서대로 모두 들어간다")
    void insertAllExactlyOneChunk() {
        NotificationMapper counting = mock(NotificationMapper.class, delegatesTo(notifications));
        doCallRealMethod().when(counting).insertAll(any(), any());

        counting.insertAll(follows(500), AT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<InsertRow>> statements = ArgumentCaptor.forClass(List.class);
        verify(counting, times(1)).insertRows(statements.capture(), eq(AT));
        assertThat(statements.getValue()).hasSize(500);
        assertThat(jdbc.queryForList("SELECT source_id FROM notification ORDER BY id", Long.class))
                .containsExactlyElementsOf(
                        LongStream.rangeClosed(1, 500).boxed().toList());
    }

    @Test
    @DisplayName("501건은 500건·1건 두 문장으로 나뉘어 입력 순서대로 모두 들어간다")
    void insertAllInChunks() {
        NotificationMapper counting = mock(NotificationMapper.class, delegatesTo(notifications));
        doCallRealMethod().when(counting).insertAll(any(), any());

        counting.insertAll(follows(501), AT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<InsertRow>> statements = ArgumentCaptor.forClass(List.class);
        verify(counting, times(2)).insertRows(statements.capture(), eq(AT));
        assertThat(statements.getAllValues()).extracting(List::size).containsExactly(500, 1);
        assertThat(jdbc.queryForList("SELECT source_id FROM notification ORDER BY id", Long.class))
                .containsExactlyElementsOf(
                        LongStream.rangeClosed(1, 501).boxed().toList());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("두 번째 문장의 중복 키는 호출자 트랜잭션이 첫 문장까지 롤백한다")
    void duplicateInSecondChunkRollsBackAll() {
        List<NewNotification> batch = new ArrayList<>(follows(500));
        batch.add(batch.getFirst());
        try {
            assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                            .executeWithoutResult(status -> notifications.insertAll(batch, AT)))
                    .isExactlyInstanceOf(DuplicateKeyException.class);
            assertThat(count()).isZero();
        } finally {
            // 테스트 트랜잭션 밖이라 setUp이 만든 행이 커밋됐다. 다음 테스트의 setUp이 지우지만 다른 클래스를 위해 지금 지운다.
            for (String table : List.of("notification", "comment", "post", "member")) {
                jdbc.update("DELETE FROM " + table);
            }
        }
    }

    @Test
    @DisplayName("예외 타입: 유일 키·외래 키·CHECK 위반이 옮기기 전 NamedParameterJdbcTemplate.batchUpdate와 같은 타입이다")
    void sameExceptionTypesAsJdbcBatch() {
        NewNotification stored = new NewNotification(bob, alice, NotificationType.FOLLOW, 1L, null, null);
        notifications.insertAll(List.of(stored), AT);
        Map<String, NewNotification> violations = Map.of(
                "uk_notification_source_recipient",
                stored,
                "fk_notification_recipient_member",
                new NewNotification(UNKNOWN, alice, NotificationType.FOLLOW, 2L, null, null),
                "ck_notification_not_self",
                new NewNotification(bob, bob, NotificationType.FOLLOW, 3L, null, null),
                "ck_notification_type_source",
                new NewNotification(bob, alice, NotificationType.FOLLOWING_POST, post + 1, post, null));

        violations.forEach((constraint, violation) -> {
            Throwable before = catchThrowable(() -> jdbcBatchInsert(violation));
            Throwable after = catchThrowable(() -> notifications.insertAll(List.of(violation), AT));
            assertThat(before).as(constraint).hasMessageContaining(constraint);
            assertThat(after)
                    .as(constraint)
                    .isExactlyInstanceOf(before.getClass())
                    .hasMessageContaining(constraint);
        });
        assertThat(count()).isEqualTo(1);
    }

    @Test
    @DisplayName("읽음: 본인 미읽음만 1행, 반복·타인은 0행, 시계가 생성보다 이르면 생성 시각으로 맞춘다")
    void markRead() {
        long id = insert(alice, bob, AT, null);

        assertThat(notifications.markRead(bob, id, MICRO_LATER)).isZero();
        assertThat(notifications.markRead(alice, id, AT.minusSeconds(1))).isEqualTo(1);
        assertThat(time("read_at", id)).isEqualTo(AT);
        assertThat(time("updated_at", id)).isEqualTo(AT.minusSeconds(1));
        assertThat(notifications.markRead(alice, id, AT.plusDays(1))).isZero();
        assertThat(time("read_at", id)).isEqualTo(AT);

        long later = insert(alice, bob, AT, null);
        assertThat(notifications.markRead(alice, later, MICRO_LATER)).isEqualTo(1);
        assertThat(time("read_at", later)).isEqualTo(MICRO_LATER);
    }

    @Test
    @DisplayName("전체 읽음: 기준 시각까지(같은 시각 포함)의 본인 미읽음만 바꾸고 바뀐 행 수를 돌려준다")
    void markAllRead() {
        long before = insert(alice, bob, AT.minusDays(1), null);
        long same = insert(alice, bob, AT, null);
        long after = insert(alice, bob, MICRO_LATER, null);
        long already = insert(alice, bob, AT.minusDays(2), AT.minusDays(2));
        long others = insert(bob, alice, AT.minusDays(1), null);

        assertThat(notifications.countUnread(alice)).isEqualTo(3);
        assertThat(notifications.markAllRead(alice, AT)).isEqualTo(2);

        assertThat(time("read_at", before)).isEqualTo(AT);
        assertThat(time("read_at", same)).isEqualTo(AT);
        assertThat(time("updated_at", same)).isEqualTo(AT);
        assertThat(time("read_at", after)).isNull();
        assertThat(time("read_at", already)).isEqualTo(AT.minusDays(2));
        assertThat(time("read_at", others)).isNull();
        assertThat(notifications.countUnread(alice)).isEqualTo(1);
        assertThat(notifications.countUnread(bob)).isEqualTo(1);
    }

    @Test
    @DisplayName("목록: 본인 것만 created_at DESC, 동률은 id DESC. 커서 위치와 그보다 새로운 행은 제외하고 LIMIT에서 멈춘다")
    void pageOrderAndCursor() {
        long old = insert(alice, bob, AT.minusNanos(1_000), null);
        long tieLow = insert(alice, bob, AT, null);
        long tieMid = insert(alice, bob, AT, null);
        long tieHigh = insert(alice, bob, AT, null);
        long newest = insert(alice, bob, MICRO_LATER, null);
        insert(bob, alice, AT, null);

        assertThat(ids(notifications.selectPage(alice, null, null, 21)))
                .containsExactly(newest, tieHigh, tieMid, tieLow, old);
        assertThat(ids(notifications.selectPage(alice, null, null, 2))).containsExactly(newest, tieHigh);
        assertThat(ids(notifications.selectPage(alice, AT, tieMid, 21))).containsExactly(tieLow, old);
        assertThat(ids(notifications.selectPage(alice, AT, tieLow, 21))).containsExactly(old);
        assertThat(ids(notifications.selectPage(alice, MICRO_LATER, newest, 2))).containsExactly(tieHigh, tieMid);
        assertThat(notifications.selectPage(alice, AT.minusNanos(1_000), old, 21))
                .isEmpty();
    }

    @Test
    @DisplayName("행: nullable 열은 null, actor의 상태·원본 이미지 열을 그대로 읽고 단건은 목록과 같은 행이며 타인 알림은 비어 있다")
    void rowColumns() {
        long follow = insert(alice, gone, AT, null);

        RawNotificationRow expected = new RawNotificationRow(
                follow, "FOLLOW", gone, "WITHDRAWN", "n-gone", null, null, null, null, false, false, null, AT);
        assertThat(notifications.selectOwned(alice, follow)).contains(expected);
        assertThat(notifications.selectPage(alice, null, null, 21)).containsExactly(expected);
        assertThat(notifications.selectOwned(bob, follow)).isEmpty();

        jdbc.update("UPDATE member SET profile_image_url = 'u', profile_image_key = 'k' WHERE id = ?", gone);
        jdbc.update("UPDATE notification SET read_at = ? WHERE id = ?", MICRO_LATER, follow);
        assertThat(notifications.selectOwned(alice, follow)).hasValueSatisfying(row -> {
            assertThat(row.actorProfileImageUrl()).isEqualTo("u");
            assertThat(row.actorProfileImageKey()).isEqualTo("k");
            assertThat(row.readAt()).isEqualTo(MICRO_LATER);
        });
    }

    @Test
    @DisplayName("대상 생존: 게시글·댓글의 삭제 여부를 각각 읽는다")
    void targetLiveness() {
        notifications.insertAll(
                List.of(new NewNotification(alice, bob, NotificationType.COMMENT, comment, post, comment)), AT);
        long id = jdbc.queryForObject("SELECT id FROM notification", Long.class);

        assertLive(id, true, true);
        jdbc.update("UPDATE comment SET deleted_at = ? WHERE id = ?", AT, comment);
        assertLive(id, true, false);
        jdbc.update("UPDATE post SET deleted_at = ? WHERE id = ?", AT, post);
        assertLive(id, false, false);
        jdbc.update("UPDATE comment SET deleted_at = NULL WHERE id = ?", comment);
        assertLive(id, false, true);
    }

    @Test
    @DisplayName("보관 정리: 후보는 cutoff보다 이른 것만 (created_at, id) 순 LIMIT, 삭제는 조건을 다시 보고 지운 행 수를 돌려준다")
    void retention() {
        long tieFirst = insert(alice, bob, AT.minusDays(1), null);
        long oldest = insert(bob, alice, AT.minusDays(2), AT);
        long tieSecond = insert(carol, bob, AT.minusDays(1), null);
        long exact = insert(alice, bob, AT, null);
        long newer = insert(alice, bob, MICRO_LATER, null);

        assertThat(notifications.expiredIds(AT, 500)).containsExactly(oldest, tieFirst, tieSecond);
        assertThat(notifications.expiredIds(AT, 2)).containsExactly(oldest, tieFirst);

        assertThat(notifications.deleteExpired(List.of(oldest, tieSecond, exact, newer, UNKNOWN), AT))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT id FROM notification ORDER BY id", Long.class))
                .containsExactly(tieFirst, exact, newer);
    }

    @Test
    @DisplayName("동적 SQL·잠금 절: 커서 조건은 커서가 있을 때만, 삭제 IN은 ID 수만큼 바인딩, 어느 문장에도 잠금 절이 없고 인덱스 힌트는 유지")
    void statementShapes() {
        Map<String, Object> page = new HashMap<>();
        page.put("recipientId", alice);
        page.put("afterCreatedAt", null);
        page.put("afterId", null);
        page.put("limit", 21);
        BoundSql first = bound("selectPage", page);
        assertThat(normalized(first))
                .contains("STRAIGHT_JOIN member m FORCE INDEX (PRIMARY)")
                .endsWith("WHERE n.recipient_id = ? ORDER BY n.created_at DESC, n.id DESC LIMIT ?");
        page.put("afterCreatedAt", AT);
        page.put("afterId", 1L);
        assertThat(normalized(bound("selectPage", page)))
                .endsWith("WHERE n.recipient_id = ? AND n.created_at <= ?"
                        + " AND (n.created_at < ? OR n.id < ?) ORDER BY n.created_at DESC, n.id DESC LIMIT ?");

        assertThat(normalized(bound("deleteExpiredRows", Map.of("ids", List.of(1L, 2L, 3L), "cutoff", AT))))
                .isEqualTo("DELETE FROM notification WHERE id IN ( ? , ? , ? ) AND created_at < ?");
        List<InsertRow> rows = List.of(
                new InsertRow(new NewNotification(1, 2, NotificationType.FOLLOW, 3, null, null), "FOLLOW"),
                new InsertRow(new NewNotification(4, 2, NotificationType.FOLLOW, 3, null, null), "FOLLOW"));
        assertThat(normalized(bound("insertRows", Map.of("rows", rows, "now", AT))))
                .endsWith("VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) , (?, ?, ?, ?, ?, ?, ?, ?, ?)");
        assertThat(normalized(bound("expiredIds", Map.of("cutoff", AT, "limit", 1))))
                .contains("FORCE INDEX (idx_notification_created_at_id)");

        Map<String, Object> anything = new HashMap<>(page);
        anything.put("ids", List.of(1L));
        anything.put("rows", rows);
        for (Method method : NotificationMapper.class.getDeclaredMethods()) {
            if (!method.isDefault() && !method.isSynthetic()) {
                assertThat(normalized(bound(method.getName(), anything)))
                        .as(method.getName())
                        .doesNotContainIgnoringCase("FOR UPDATE")
                        .doesNotContainIgnoringCase("FOR SHARE")
                        .doesNotContainIgnoringCase("SKIP LOCKED");
            }
        }
    }

    // ---------------------------------------------------------------- 도우미

    /** 옮기기 전 저장소의 삽입(같은 SQL, {@code batchUpdate}). 예외 타입 비교에만 쓴다. */
    private void jdbcBatchInsert(NewNotification n) {
        named.batchUpdate(
                "INSERT INTO notification (recipient_id, actor_id, type, source_type, source_id, post_id, comment_id,"
                        + " created_at, updated_at)"
                        + " VALUES (:recipient, :actor, :type, :sourceType, :sourceId, :postId, :commentId, :now, :now)",
                new SqlParameterSource[] {
                    new MapSqlParameterSource()
                            .addValue("recipient", n.recipientId())
                            .addValue("actor", n.actorId())
                            .addValue("type", n.type().name())
                            .addValue("sourceType", n.type().sourceType())
                            .addValue("sourceId", n.sourceId())
                            .addValue("postId", n.postId(), Types.BIGINT)
                            .addValue("commentId", n.commentId(), Types.BIGINT)
                            .addValue("now", AT)
                });
    }

    /** 원천 ID 1부터 {@code count}까지의 팔로우 알림. */
    private List<NewNotification> follows(int count) {
        return LongStream.rangeClosed(1, count)
                .mapToObj(source -> new NewNotification(bob, alice, NotificationType.FOLLOW, source, null, null))
                .toList();
    }

    private BoundSql bound(String id, Map<String, Object> parameters) {
        return sqlSessionFactory
                .getConfiguration()
                .getMappedStatement(NotificationMapper.class.getName() + "." + id)
                .getBoundSql(parameters);
    }

    private static String normalized(BoundSql sql) {
        return sql.getSql().replaceAll("\\s+", " ").trim();
    }

    private void assertLive(long id, boolean postLive, boolean commentLive) {
        assertThat(notifications.selectOwned(alice, id)).hasValueSatisfying(row -> {
            assertThat(row.postId()).isEqualTo(post);
            assertThat(row.commentId()).isEqualTo(comment);
            assertThat(row.postLive()).isEqualTo(postLive);
            assertThat(row.commentLive()).isEqualTo(commentLive);
        });
    }

    private static List<Long> ids(List<RawNotificationRow> rows) {
        List<Long> ids = new ArrayList<>();
        rows.forEach(row -> ids.add(row.id()));
        return ids;
    }

    private static String row(Object... columns) {
        return String.join("|", Arrays.stream(columns).map(String::valueOf).toList());
    }

    private long count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification", Long.class);
    }

    private LocalDateTime time(String column, long id) {
        return jdbc.queryForObject("SELECT " + column + " FROM notification WHERE id = ?", LocalDateTime.class, id);
    }

    private long insert(long recipient, long actor, LocalDateTime createdAt, LocalDateTime readAt) {
        long source = ++sourceSeq;
        jdbc.update(
                "INSERT INTO notification (recipient_id, actor_id, type, source_type, source_id, read_at, created_at,"
                        + " updated_at) VALUES (?, ?, 'FOLLOW', 'FOLLOW', ?, ?, ?, ?)",
                recipient,
                actor,
                source,
                readAt,
                createdAt,
                createdAt);
        return jdbc.queryForObject("SELECT id FROM notification WHERE source_id = ?", Long.class, source);
    }

    private long member(String nickname, String status) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, withdrawn_at,"
                        + " created_at, updated_at) VALUES (?, 'synthetic', ?, 'USER', ?, 0, ?, ?, ?)",
                nickname + "@example.com",
                nickname,
                status,
                status.equals("WITHDRAWN") ? AT : null,
                AT,
                AT);
        return jdbc.queryForObject("SELECT id FROM member WHERE nickname = ?", Long.class, nickname);
    }

    private void follow(long follower, long following) {
        jdbc.update(
                "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (?, ?, ?, ?)",
                follower,
                following,
                AT,
                AT);
    }

    private long post(long memberId) {
        jdbc.update(
                "INSERT INTO post (member_id, category, title, content, created_at, updated_at)"
                        + " VALUES (?, 'FREE', '제목', '본문', ?, ?)",
                memberId,
                AT,
                AT);
        return jdbc.queryForObject("SELECT MAX(id) FROM post", Long.class);
    }

    private long comment(long postId, long memberId) {
        jdbc.update(
                "INSERT INTO comment (post_id, member_id, content, created_at, updated_at) VALUES (?, ?, '댓글', ?, ?)",
                postId,
                memberId,
                AT,
                AT);
        return jdbc.queryForObject("SELECT MAX(id) FROM comment", Long.class);
    }
}
