package com.agrihungry.comment.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.comment.mapper.CommentMapper.LiveComment;
import com.agrihungry.comment.mapper.CommentMapper.MemberLock;
import com.agrihungry.comment.mapper.CommentMapper.MentionRow;
import com.agrihungry.comment.mapper.CommentMapper.RawCommentRow;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 댓글 매퍼를 실제 MySQL(Flyway 스키마)에서 직접 본다({@code docs/db/mybatis.md} 테스트 방법). 각 테스트는 한 트랜잭션이며 끝나면 되돌린다. */
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class CommentMapperIntegrationTest {

    private static final long UNKNOWN = 999_999;
    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);

    @Autowired
    private CommentMapper comments;

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Autowired
    private JdbcTemplate jdbc;

    private long writer;
    private long withdrawn;
    private long post;
    private long deletedPost;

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
        writer = member("c-writer", "USER", "ACTIVE");
        withdrawn = member("c-gone", "ADMIN", "WITHDRAWN");
        post = post(writer, null);
        deletedPost = post(writer, AT);
    }

    @Test
    @DisplayName("모든 추상 메서드에 XML 문장이 있다")
    void statementsExist() {
        assertThat(Arrays.stream(CommentMapper.class.getDeclaredMethods())
                        .filter(method -> !method.isDefault() && !method.isSynthetic()))
                .extracting(Method::getName)
                .isNotEmpty()
                .allSatisfy(name -> assertThat(sqlSessionFactory
                                .getConfiguration()
                                .hasStatement(CommentMapper.class.getName() + "." + name))
                        .as(name)
                        .isTrue());
    }

    @Test
    @DisplayName("결과 없음: Optional은 빈 값, 목록은 빈 목록, boolean은 false, 빈 ID 목록은 쿼리 없이 빈 결과")
    void noResult() {
        assertThat(comments.lockMember(UNKNOWN)).isEmpty();
        assertThat(comments.lockLivePost(UNKNOWN)).isFalse();
        assertThat(comments.lockLivePost(deletedPost)).isFalse();
        assertThat(comments.livePostExists(UNKNOWN)).isFalse();
        assertThat(comments.livePostExists(deletedPost)).isFalse();
        assertThat(comments.lockActiveMembers(List.of())).isEmpty();
        assertThat(comments.lockActiveMembers(List.of(withdrawn, UNKNOWN))).isEmpty();
        assertThat(comments.lockLiveComment(post, UNKNOWN)).isEmpty();
        assertThat(comments.count(post)).isZero();
        assertThat(comments.selectPage(post, 20, 0)).isEmpty();
        assertThat(comments.selectById(UNKNOWN)).isEmpty();
        assertThat(comments.mentions(List.of())).isEmpty();
        assertThat(comments.mentions(List.of(UNKNOWN))).isEmpty();
        comments.insertMentions(UNKNOWN, List.of(), AT);
    }

    @Test
    @DisplayName("잠금 조회: 회원 역할·상태, 살아 있는 게시글, 활성 회원만 ID 오름차순")
    void locks() {
        long second = member("c-second", "USER", "ACTIVE");

        assertThat(comments.lockMember(writer)).contains(new MemberLock("USER", "ACTIVE"));
        assertThat(comments.lockMember(withdrawn)).contains(new MemberLock("ADMIN", "WITHDRAWN"));
        assertThat(comments.lockLivePost(post)).isTrue();
        assertThat(comments.livePostExists(post)).isTrue();
        assertThat(comments.lockActiveMembers(List.of(second, withdrawn, writer, UNKNOWN)))
                .containsExactly(writer, second);
    }

    @Test
    @DisplayName("작성: 생성 키가 저장된 행의 ID이고 마이크로초·따옴표·특수문자가 그대로다. 이미지 열 NULL은 null")
    void insertAndRead() {
        String content = "'; DROP TABLE comment; -- \"%_!\\ #{x} <b>";
        long first = comments.insertComment(post, writer, content, AT);
        long second = comments.insertComment(post, writer, "둘", AT);

        assertThat(second).isGreaterThan(first);
        assertThat(jdbc.queryForObject("SELECT content FROM comment WHERE id = ?", String.class, first))
                .isEqualTo(content);
        assertThat(comments.selectById(first))
                .contains(new RawCommentRow(first, writer, "ACTIVE", "c-writer", null, null, content, false, AT, AT));

        jdbc.update("UPDATE member SET profile_image_url = 'u', profile_image_key = 'k' WHERE id = ?", writer);
        assertThat(comments.selectById(first)).hasValueSatisfying(row -> {
            assertThat(row.profileImageUrl()).isEqualTo("u");
            assertThat(row.profileImageKey()).isEqualTo("k");
        });
    }

    @Test
    @DisplayName("목록: created_at 오름차순, 동률은 id 오름차순, LIMIT·OFFSET 경계, 삭제 댓글도 자리와 개수를 유지한다")
    void pageOrder() {
        long late = comments.insertComment(post, writer, "late", AT.plusNanos(1_000));
        long tieLow = comments.insertComment(post, writer, "a", AT);
        long tieHigh = comments.insertComment(post, writer, "b", AT);
        comments.softDelete(tieHigh, AT.plusDays(1));

        assertThat(comments.selectPage(post, 20, 0))
                .extracting(RawCommentRow::id)
                .containsExactly(tieLow, tieHigh, late);
        assertThat(comments.selectPage(post, 1, 1)).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(tieHigh);
            assertThat(row.deleted()).isTrue();
        });
        assertThat(comments.selectPage(post, 2, 3)).isEmpty();
        assertThat(comments.count(post)).isEqualTo(3);
    }

    @Test
    @DisplayName("삭제: 잠금 조회는 같은 게시글의 살아 있는 댓글만, 삭제는 시각만 채운다")
    void softDelete() {
        long id = comments.insertComment(post, writer, "본문", AT);
        assertThat(comments.lockLiveComment(post, id)).contains(new LiveComment(writer, "본문", AT, AT));
        assertThat(comments.lockLiveComment(deletedPost, id)).isEmpty();

        comments.softDelete(id, AT.plusSeconds(1));

        assertThat(comments.lockLiveComment(post, id)).isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM comment WHERE id = ? AND content = '본문' AND deleted_at = ?"
                                + " AND updated_at = ?",
                        Long.class,
                        id,
                        AT.plusSeconds(1),
                        AT.plusSeconds(1)))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("언급: 요청 순서로 저장되고 댓글 ID → 저장 순서로 읽는다. 중복은 DuplicateKeyException, 없는 회원은 무결성 예외")
    void mentions() {
        long second = member("c-second", "USER", "ACTIVE");
        long a = comments.insertComment(post, writer, "a", AT);
        long b = comments.insertComment(post, writer, "b", AT);
        comments.insertMentions(b, List.of(second, writer), AT);
        comments.insertMentions(a, List.of(withdrawn), AT);

        assertThat(comments.mentions(List.of(b, a)))
                .containsExactly(
                        new MentionRow(a, withdrawn, "WITHDRAWN", "c-gone"),
                        new MentionRow(b, second, "ACTIVE", "c-second"),
                        new MentionRow(b, writer, "ACTIVE", "c-writer"));
        assertThatThrownBy(() -> comments.insertMentions(a, List.of(withdrawn), AT))
                .isExactlyInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> comments.insertMentions(a, List.of(UNKNOWN), AT))
                .isExactlyInstanceOf(DataIntegrityViolationException.class);
    }

    private long member(String nickname, String role, String status) {
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, withdrawn_at,"
                        + " created_at, updated_at) VALUES (?, 'synthetic', ?, ?, ?, 0, ?, ?, ?)",
                nickname + "@example.com",
                nickname,
                role,
                status,
                status.equals("WITHDRAWN") ? AT : null,
                AT,
                AT);
        return jdbc.queryForObject("SELECT id FROM member WHERE nickname = ?", Long.class, nickname);
    }

    private long post(long memberId, LocalDateTime deletedAt) {
        jdbc.update(
                "INSERT INTO post (member_id, category, title, content, deleted_at, created_at, updated_at)"
                        + " VALUES (?, 'FREE', '제목', '본문', ?, ?, ?)",
                memberId,
                deletedAt,
                AT,
                AT);
        return jdbc.queryForObject("SELECT MAX(id) FROM post", Long.class);
    }
}
