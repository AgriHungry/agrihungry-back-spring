package com.agrihungry.community.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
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
import org.testcontainers.junit.jupiter.Testcontainers;

/** 게시글·이미지·댓글·멘션·좋아요·일별 조회 스키마의 제약을 실제 MySQL(Flyway 적용)로 검증한다. (W15 초안) */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
class CommunitySchemaTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 9, 0, 0);
    private static final String EMOJI = "😀"; // 코드포인트 1개, UTF-8 4바이트

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void cleanUp() {
        // FK가 삭제를 막으므로 자식부터 지운다. 다른 스키마 테스트의 member 정리를 방해하지 않도록 끝나고도 비운다.
        for (String table : List.of(
                "notification",
                "post_daily_view",
                "post_like",
                "comment_mention",
                "comment",
                "post_image",
                "post",
                "social_account")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM member");
    }

    @Test
    @DisplayName("Flyway 이력에 커뮤니티 마이그레이션 202612010910이 성공으로 기록된다")
    void flywayHistory_recordsCommunityMigration() {
        assertThat(jdbc.queryForObject(
                        "SELECT description FROM flyway_schema_history WHERE version = '202612010910'", String.class))
                .isEqualTo("create community");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '202612010910' AND success = TRUE",
                        Integer.class))
                .isEqualTo(1);
        // W06 member 마이그레이션이 먼저 적용되어 있어야 한다. W07(202612010900)과의 순서는 문서로만 다룬다.
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '202611301000' AND success = 1",
                        Integer.class))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("게시글은 존재하는 회원만 작성자로 가질 수 있다")
    void post_requiresExistingMember() {
        assertThatThrownBy(() -> insertPost(999_999L, "FREE"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_post_member");
    }

    @Test
    @DisplayName("카테고리는 FREE, PEST, CROP만 허용한다")
    void post_category_restricted() {
        long member = insertMember("a@example.com", "농부1");

        insertPost(member, "FREE");
        insertPost(member, "PEST");
        insertPost(member, "CROP");

        assertThatThrownBy(() -> insertPost(member, "NOTICE"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_category");
        assertThatThrownBy(() -> insertPost(member, "free"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_category");
        assertThatThrownBy(() -> insertPost(member, "Pest"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_category");
    }

    @Test
    @DisplayName("품목 ID는 NULL을 허용하고 카탈로그 FK 없이 논리 값만 저장한다")
    void post_itemId_nullableLogicalReference() {
        long member = insertMember("a@example.com", "농부1");
        long withoutItem = insertPost(member, "FREE");
        long withItem = insertPost(member, "CROP");
        jdbc.update("UPDATE post SET item_id = 987654321 WHERE id = ?", withItem);

        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, withoutItem))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT item_id FROM post WHERE id = ?", Long.class, withItem))
                .isEqualTo(987654321L);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE"
                                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'post'"
                                + " AND COLUMN_NAME = 'item_id' AND REFERENCED_TABLE_NAME IS NOT NULL",
                        Integer.class))
                .isZero();
    }

    @Test
    @DisplayName("제목은 100, 본문은 5000 유니코드 코드포인트까지 저장한다")
    void post_titleAndContent_codePointLimits() {
        long member = insertMember("a@example.com", "농부1");

        assertThatCode(() -> insertPostWithText(member, EMOJI.repeat(100), EMOJI.repeat(5000)))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> insertPostWithText(member, EMOJI.repeat(101), "내용"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertPostWithText(member, "제목", EMOJI.repeat(5001)))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT CHAR_LENGTH(content) FROM post", Integer.class))
                .isEqualTo(5000);
    }

    @Test
    @DisplayName("수정 여부는 edited_at으로만 판단하고 updated_at은 삭제 같은 다른 변경에도 달라진다")
    void post_editedState_controlledByEditedAt() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");

        assertThat(jdbc.queryForObject("SELECT edited_at IS NULL FROM post WHERE id = ?", Boolean.class, post))
                .isTrue();

        // 삭제는 updated_at만 바꾸고 수정 상태를 만들지 않는다.
        jdbc.update(
                "UPDATE post SET deleted_at = ?, updated_at = ? WHERE id = ?",
                T0.plusMinutes(5),
                T0.plusMinutes(5),
                post);
        Map<String, Object> deleted = jdbc.queryForMap("SELECT edited_at, updated_at FROM post WHERE id = ?", post);
        assertThat(deleted.get("edited_at")).isNull();
        assertThat(deleted.get("updated_at")).isNotNull();

        long other = insertPost(member, "PEST");
        jdbc.update(
                "UPDATE post SET edited_at = ?, updated_at = ? WHERE id = ?",
                T0.plusMinutes(1),
                T0.plusMinutes(1),
                other);
        assertThat(jdbc.queryForObject("SELECT edited_at IS NOT NULL FROM post WHERE id = ?", Boolean.class, other))
                .isTrue();

        assertThatThrownBy(() -> jdbc.update("UPDATE post SET edited_at = ? WHERE id = ?", T0.minusSeconds(1), other))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_edited_at");
    }

    @Test
    @DisplayName("게시글 soft delete는 원본 행과 내용을 보존하고 삭제 시각이 생성 시각보다 앞설 수 없다")
    void post_softDelete_preservesRow() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPostWithText(member, "제목", "원본 내용");

        jdbc.update(
                "UPDATE post SET deleted_at = ?, updated_at = ? WHERE id = ?", T0.plusHours(1), T0.plusHours(1), post);

        Map<String, Object> row =
                jdbc.queryForMap("SELECT title, content, member_id, deleted_at FROM post WHERE id = ?", post);
        assertThat(row.get("title")).isEqualTo("제목");
        assertThat(row.get("content")).isEqualTo("원본 내용");
        assertThat(((Number) row.get("member_id")).longValue()).isEqualTo(member);
        assertThat(row.get("deleted_at")).isNotNull();
        assertThatThrownBy(() -> jdbc.update("UPDATE post SET deleted_at = ? WHERE id = ?", T0.minusDays(1), post))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_deleted_at");
    }

    @Test
    @DisplayName("회원이 탈퇴(soft)해도 게시글·댓글의 작성자 연결은 유지된다")
    void withdrawnMember_keepsOwnership() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        long comment = insertComment(post, member, "댓글");

        jdbc.update("UPDATE member SET status = 'WITHDRAWN', withdrawn_at = ? WHERE id = ?", T0.plusDays(1), member);

        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM post p JOIN member m ON m.id = p.member_id"
                                + " WHERE p.id = ? AND m.status = 'WITHDRAWN'",
                        Integer.class,
                        post))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT member_id FROM comment WHERE id = ?", Long.class, comment))
                .isEqualTo(member);
    }

    @Test
    @DisplayName("회원·게시글·댓글을 물리 삭제해도 자식 데이터가 연쇄 삭제되지 않고 거부된다")
    void physicalDelete_isRestricted_noCascade() {
        long author = insertMember("a@example.com", "농부1");
        long other = insertMember("b@example.com", "농부2");
        long post = insertPost(author, "FREE");
        long comment = insertComment(post, author, "댓글");
        insertMention(comment, other);
        insertImage(post, "posts/a.png", 1);
        insertLike(post, other);
        insertView(post, LocalDate.of(2026, 12, 1), other, null);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM member WHERE id = ?", author))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM member WHERE id = ?", other))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM post WHERE id = ?", post))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM comment WHERE id = ?", comment))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(count("post")).isEqualTo(1);
        assertThat(count("comment")).isEqualTo(1);
        assertThat(count("comment_mention")).isEqualTo(1);
        assertThat(count("post_image")).isEqualTo(1);
        assertThat(count("post_like")).isEqualTo(1);
        assertThat(count("post_daily_view")).isEqualTo(1);
    }

    @Test
    @DisplayName("이미지 순서는 1~5만 허용하고 게시글 안에서 중복될 수 없다")
    void postImage_positionRangeAndUniqueness() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        long otherPost = insertPost(member, "PEST");

        for (int position = 1; position <= 5; position++) {
            insertImage(post, "posts/" + position + ".png", position);
        }

        assertThatThrownBy(() -> insertImage(post, "posts/zero.png", 0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_position");
        assertThatThrownBy(() -> insertImage(post, "posts/six.png", 6))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_position");
        assertThatThrownBy(() -> insertImage(post, "posts/dup.png", 3))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_post_image_post_position");
        // 다른 게시글에서는 같은 순서를 쓸 수 있다.
        insertImage(otherPost, "posts/other-1.png", 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_image WHERE post_id = ?", Integer.class, post))
                .isEqualTo(5);
    }

    @Test
    @DisplayName("이미지는 존재하는 게시글에만 붙고 최종 객체 키는 대소문자를 구분해 유일하다")
    void postImage_postFkAndObjectKey() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");

        assertThatThrownBy(() -> insertImage(999_999L, "posts/x.png", 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_post_image_post");

        insertImage(post, "posts/Key.png", 1);
        insertImage(post, "posts/key.png", 2);
        assertThatThrownBy(() -> insertImage(post, "posts/Key.png", 3))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_post_image_object_key");
    }

    @Test
    @DisplayName(
            "W18: PRIVATE 행은 소유자·형식·크기가 모두 NOT NULL이어야 한다(NULL이 CHECK의 UNKNOWN으로 통과하지 않는다). 레거시 행은 기본 LEGACY_PUBLIC")
    void postImage_privateRowRequiresMetadata() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        String sql = "INSERT INTO post_image (post_id, member_id, object_key, storage, content_type, byte_size,"
                + " position, expires_at, created_at) VALUES (NULL, ?, ?, 'PRIVATE', ?, ?, NULL, ?, ?)";
        LocalDateTime expires = T0.plusHours(24);

        jdbc.update(sql, member, "post-images/ok.png", "image/png", 10, expires, T0);
        assertThatThrownBy(() -> jdbc.update(sql, member, "post-images/a.png", null, 10, expires, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_private");
        assertThatThrownBy(() -> jdbc.update(sql, member, "post-images/b.png", "image/png", null, expires, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_private");
        assertThatThrownBy(() -> jdbc.update(sql, null, "post-images/c.png", "image/png", 10, expires, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_private");
        assertThatThrownBy(() -> jdbc.update(sql, member, "post-images/d.gif", "image/gif", 10, expires, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_private");
        assertThatThrownBy(() -> jdbc.update(sql, member, "post-images/e.png", "image/png", 0, expires, T0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_image_private");

        insertImage(post, "posts/legacy.png", 1);
        assertThat(jdbc.queryForObject(
                        "SELECT storage FROM post_image WHERE object_key = 'posts/legacy.png'", String.class))
                .isEqualTo("LEGACY_PUBLIC");
    }

    @Test
    @DisplayName("댓글은 존재하는 게시글·회원이 필요하고 500 코드포인트까지 저장한다")
    void comment_fkAndContentLimit() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");

        assertThatThrownBy(() -> insertComment(999_999L, member, "댓글"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_comment_post");
        assertThatThrownBy(() -> insertComment(post, 999_999L, "댓글"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_comment_member");
        assertThatCode(() -> insertComment(post, member, EMOJI.repeat(500))).doesNotThrowAnyException();
        assertThatThrownBy(() -> insertComment(post, member, EMOJI.repeat(501)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @DisplayName("댓글 soft delete는 행과 내용을 보존하고 살아 있는 댓글만 센다")
    void comment_softDelete_preservesContentAndCountsLiveRows() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        long kept = insertComment(post, member, "남는 댓글");
        long removed = insertComment(post, member, "삭제될 댓글");

        jdbc.update(
                "UPDATE comment SET deleted_at = ?, updated_at = ? WHERE id = ?",
                T0.plusMinutes(3),
                T0.plusMinutes(3),
                removed);

        assertThat(jdbc.queryForObject("SELECT content FROM comment WHERE id = ?", String.class, removed))
                .isEqualTo("삭제될 댓글");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM comment WHERE post_id = ?", Integer.class, post))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM comment WHERE post_id = ? AND deleted_at IS NULL", Integer.class, post))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT id FROM comment WHERE post_id = ? AND deleted_at IS NULL", Long.class, post))
                .isEqualTo(kept);
        assertThatThrownBy(() -> jdbc.update("UPDATE comment SET deleted_at = ? WHERE id = ?", T0.minusDays(1), kept))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_comment_deleted_at");
    }

    @Test
    @DisplayName("같은 댓글에 같은 회원을 중복 멘션할 수 없다")
    void commentMention_uniquePerCommentAndMember() {
        long author = insertMember("a@example.com", "농부1");
        long mentioned = insertMember("b@example.com", "농부2");
        long post = insertPost(author, "FREE");
        long comment = insertComment(post, author, "@농부2");

        insertMention(comment, mentioned);

        assertThatThrownBy(() -> insertMention(comment, mentioned))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_comment_mention_comment_member");
        assertThatThrownBy(() -> insertMention(comment, 999_999L))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_comment_mention_member");
        long anotherComment = insertComment(post, author, "@농부2 again");
        insertMention(anotherComment, mentioned);
    }

    @Test
    @DisplayName("한 회원은 같은 게시글에 좋아요를 한 번만 남길 수 있다")
    void postLike_uniquePerPostAndMember() {
        long author = insertMember("a@example.com", "농부1");
        long fan = insertMember("b@example.com", "농부2");
        long post = insertPost(author, "FREE");
        long otherPost = insertPost(author, "CROP");

        insertLike(post, fan);

        assertThatThrownBy(() -> insertLike(post, fan))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_post_like_post_member");
        insertLike(post, author);
        insertLike(otherPost, fan);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_like WHERE post_id = ?", Integer.class, post))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("일별 조회는 회원과 비회원 중 정확히 한 종류의 조회자만 가진다")
    void dailyView_exactlyOneViewer() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        LocalDate day = LocalDate.of(2026, 12, 1);

        insertView(post, day, member, null);
        insertView(post, day, null, guestHash(1));

        assertThatThrownBy(() -> insertView(post, day, member, guestHash(2)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_daily_view_viewer");
        assertThatThrownBy(() -> insertView(post, day, null, null))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_daily_view_viewer");
    }

    @Test
    @DisplayName("같은 날 같은 회원은 한 번, 같은 비회원 해시도 한 번만 기록되고 서로의 유일성을 막지 않는다")
    void dailyView_separateUniqueGuards() {
        long author = insertMember("a@example.com", "농부1");
        long reader = insertMember("b@example.com", "농부2");
        long post = insertPost(author, "FREE");
        long otherPost = insertPost(author, "PEST");
        LocalDate day = LocalDate.of(2026, 12, 1);

        insertView(post, day, reader, null);
        insertView(post, day, null, guestHash(7));

        assertThatThrownBy(() -> insertView(post, day, reader, null))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_post_daily_view_member");
        assertThatThrownBy(() -> insertView(post, day, null, guestHash(7)))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_post_daily_view_guest");

        // 다른 회원·다른 비회원·다른 게시글은 같은 날에도 별도로 기록된다. 비회원 행끼리 member_id NULL이 충돌하지 않는다.
        insertView(post, day, author, null);
        insertView(post, day, null, guestHash(8));
        insertView(otherPost, day, reader, null);
        insertView(otherPost, day, null, guestHash(7));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM post_daily_view WHERE post_id = ?", Integer.class, post))
                .isEqualTo(4);
    }

    @Test
    @DisplayName("KST 날짜가 바뀌면 같은 조회자가 다시 기록된다")
    void dailyView_kstDayRollover() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        LocalDate beforeMidnight =
                LocalDateTime.of(2026, 12, 1, 23, 59, 59, 999_999_000).toLocalDate();
        LocalDate afterMidnight = LocalDateTime.of(2026, 12, 2, 0, 0, 0).toLocalDate();

        insertView(post, beforeMidnight, member, null);
        insertView(post, beforeMidnight, null, guestHash(1));
        insertView(post, afterMidnight, member, null);
        insertView(post, afterMidnight, null, guestHash(1));

        assertThat(beforeMidnight).isNotEqualTo(afterMidnight);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(DISTINCT view_date) FROM post_daily_view WHERE post_id = ?", Integer.class, post))
                .isEqualTo(2);
        assertThatThrownBy(() -> insertView(post, afterMidnight, member, null))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("비회원 해시는 32바이트만 허용하고 조회 대상 FK가 필요하다")
    void dailyView_guestHashLengthAndFks() {
        long member = insertMember("a@example.com", "농부1");
        long post = insertPost(member, "FREE");
        LocalDate day = LocalDate.of(2026, 12, 1);

        assertThatThrownBy(() -> insertView(post, day, null, new byte[31]))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_post_daily_view_guest_hash");
        assertThatThrownBy(() -> insertView(post, day, null, new byte[33])).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertView(999_999L, day, null, guestHash(1)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_post_daily_view_post");
        assertThatThrownBy(() -> insertView(post, day, 999_999L, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_post_daily_view_member");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private long insertReturningId(String sql, Object... args) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                con -> {
                    PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    for (int i = 0; i < args.length; i++) {
                        ps.setObject(i + 1, args[i]);
                    }
                    return ps;
                },
                keys);
        return keys.getKey().longValue();
    }

    private long insertMember(String email, String nickname) {
        return insertReturningId(
                "INSERT INTO member (email, nickname, role, status, created_at, updated_at)"
                        + " VALUES (?, ?, 'USER', 'ACTIVE', ?, ?)",
                email,
                nickname,
                T0,
                T0);
    }

    private long insertPost(long memberId, String category) {
        return insertReturningId(
                "INSERT INTO post (member_id, category, title, content, created_at, updated_at)"
                        + " VALUES (?, ?, '제목', '내용', ?, ?)",
                memberId,
                category,
                T0,
                T0);
    }

    private long insertPostWithText(long memberId, String title, String content) {
        return insertReturningId(
                "INSERT INTO post (member_id, category, title, content, created_at, updated_at)"
                        + " VALUES (?, 'FREE', ?, ?, ?, ?)",
                memberId,
                title,
                content,
                T0,
                T0);
    }

    private void insertImage(long postId, String objectKey, int position) {
        insertReturningId(
                "INSERT INTO post_image (post_id, object_key, position, created_at) VALUES (?, ?, ?, ?)",
                postId,
                objectKey,
                position,
                T0);
    }

    private long insertComment(long postId, long memberId, String content) {
        return insertReturningId(
                "INSERT INTO comment (post_id, member_id, content, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                postId,
                memberId,
                content,
                T0,
                T0);
    }

    private void insertMention(long commentId, long mentionedMemberId) {
        insertReturningId(
                "INSERT INTO comment_mention (comment_id, mentioned_member_id, created_at) VALUES (?, ?, ?)",
                commentId,
                mentionedMemberId,
                T0);
    }

    private void insertLike(long postId, long memberId) {
        insertReturningId(
                "INSERT INTO post_like (post_id, member_id, created_at) VALUES (?, ?, ?)", postId, memberId, T0);
    }

    private void insertView(long postId, LocalDate viewDate, Long memberId, byte[] guestHash) {
        insertReturningId(
                "INSERT INTO post_daily_view (post_id, view_date, member_id, guest_hash, created_at)"
                        + " VALUES (?, ?, ?, ?, ?)",
                postId,
                viewDate,
                memberId,
                guestHash,
                T0);
    }

    private static byte[] guestHash(int seed) {
        byte[] hash = new byte[32];
        hash[0] = (byte) seed;
        return hash;
    }
}
