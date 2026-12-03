package com.agrihungry.comment.repository;

import com.agrihungry.image.ProfileImageUrls;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 댓글·언급 SQL(W20). 스키마는 W15({@code V202612010910})의 {@code comment}·{@code comment_mention}을 그대로 쓴다. 값은 모두 이름 있는 파라미터로 바인딩한다.
 *
 * <p>잠금 조회는 서비스가 연 쓰기 트랜잭션 안에서만 호출한다. 잠금 순서는 항상 작성 회원 → 게시글 → 언급 회원(ID 오름차순) → 댓글이다. 게시글 삭제(P-6)도 회원 → 게시글
 * 순서로 잠그므로 교착 없이 직렬화된다.
 */
@Repository
@RequiredArgsConstructor
public class CommentJdbcRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final ProfileImageUrls profileImages;

    public record MemberLock(String role, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    public record LiveComment(long memberId, LocalDateTime createdAt) {}

    /** 작성자 정보는 탈퇴 여부를 판단할 수 있도록 상태와 함께 읽는다. */
    public record CommentRow(
            long id,
            long memberId,
            String memberStatus,
            String nickname,
            String profileImageUrl,
            String content,
            boolean deleted,
            LocalDateTime createdAt) {}

    public record MentionRow(long commentId, long memberId, String memberStatus, String nickname) {}

    // ---------------------------------------------------------------- 잠금·쓰기

    /** 회원 행을 공유 잠금으로 읽는다. 같은 트랜잭션이 끝날 때까지 탈퇴(UPDATE)가 기다린다. */
    public Optional<MemberLock> lockMember(long memberId) {
        return first(jdbc.query(
                "SELECT role, status FROM member WHERE id = :id FOR SHARE",
                new MapSqlParameterSource("id", memberId),
                (rs, i) -> new MemberLock(rs.getString("role"), rs.getString("status"))));
    }

    /** 삭제되지 않은 게시글을 공유 잠금으로 확인한다. 진행 중인 게시글 삭제(배타 잠금)가 끝날 때까지 기다리고, 이미 삭제됐다면 비어 있다. */
    public boolean lockLivePost(long postId) {
        return !jdbc.queryForList(
                        "SELECT id FROM post WHERE id = :id AND deleted_at IS NULL FOR SHARE",
                        new MapSqlParameterSource("id", postId),
                        Long.class)
                .isEmpty();
    }

    /**
     * 언급 대상 중 활성 회원의 ID를 공유 잠금으로 읽는다. 커밋 전까지 언급 대상의 탈퇴가 기다리므로 "활성 회원만 언급" 검사와 저장이 같은 스냅샷 위에서 일어난다. PK 범위를 오름차순으로
     * 읽으므로 잠금 순서가 일정하다.
     */
    public List<Long> lockActiveMembers(Collection<Long> memberIds) {
        return jdbc.queryForList(
                "SELECT id FROM member WHERE id IN (:ids) AND status = 'ACTIVE' ORDER BY id FOR SHARE",
                new MapSqlParameterSource("ids", memberIds),
                Long.class);
    }

    public long insertComment(long postId, long memberId, String content, LocalDateTime now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                "INSERT INTO comment (post_id, member_id, content, created_at, updated_at)"
                        + " VALUES (:postId, :memberId, :content, :now, :now)",
                new MapSqlParameterSource()
                        .addValue("postId", postId)
                        .addValue("memberId", memberId)
                        .addValue("content", content)
                        .addValue("now", now),
                keys,
                new String[] {"id"});
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("comment id was not generated");
        }
        return key.longValue();
    }

    /** 요청 순서(중복 제거 후)대로 넣는다. 조회는 {@code comment_mention.id} 순이므로 응답 순서가 요청 순서와 같다. */
    public void insertMentions(long commentId, List<Long> memberIds, LocalDateTime now) {
        if (memberIds.isEmpty()) {
            return;
        }
        SqlParameterSource[] batch = memberIds.stream()
                .map(memberId -> new MapSqlParameterSource()
                        .addValue("commentId", commentId)
                        .addValue("memberId", memberId)
                        .addValue("now", now))
                .toArray(SqlParameterSource[]::new);
        jdbc.batchUpdate(
                "INSERT INTO comment_mention (comment_id, mentioned_member_id, created_at)"
                        + " VALUES (:commentId, :memberId, :now)",
                batch);
    }

    /** 이 게시글에 속한, 삭제되지 않은 댓글을 배타 잠금으로 읽는다. 다른 게시글의 댓글 ID는 비어 있다. */
    public Optional<LiveComment> lockLiveComment(long postId, long commentId) {
        return first(jdbc.query(
                "SELECT member_id, created_at FROM comment"
                        + " WHERE id = :id AND post_id = :postId AND deleted_at IS NULL FOR UPDATE",
                new MapSqlParameterSource().addValue("id", commentId).addValue("postId", postId),
                (rs, i) -> new LiveComment(rs.getLong("member_id"), rs.getObject("created_at", LocalDateTime.class))));
    }

    /** 행·본문·언급 행은 그대로 두고 삭제 시각만 채운다. */
    public void softDelete(long commentId, LocalDateTime deletedAt) {
        jdbc.update(
                "UPDATE comment SET deleted_at = :at, updated_at = :at WHERE id = :id",
                new MapSqlParameterSource().addValue("id", commentId).addValue("at", deletedAt));
    }

    // ---------------------------------------------------------------- 조회

    public boolean livePostExists(long postId) {
        return !jdbc.queryForList(
                        "SELECT id FROM post WHERE id = :id AND deleted_at IS NULL",
                        new MapSqlParameterSource("id", postId),
                        Long.class)
                .isEmpty();
    }

    /** 삭제된 댓글도 자리를 유지하므로 총 개수에 포함한다(게시글 {@code commentCount}와 다르다). */
    public long count(long postId) {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM comment WHERE post_id = :postId",
                new MapSqlParameterSource("postId", postId),
                Long.class);
        return total == null ? 0 : total;
    }

    /** 오래된순({@code created_at ASC, id ASC}). {@code idx_comment_post_id_created_at_id}를 그대로 따른다. */
    public List<CommentRow> page(long postId, int limit, long offset) {
        return jdbc.query(
                COMMENT_SELECT + " WHERE c.post_id = :postId ORDER BY c.created_at ASC, c.id ASC"
                        + " LIMIT :limit OFFSET :offset",
                new MapSqlParameterSource()
                        .addValue("postId", postId)
                        .addValue("limit", limit)
                        .addValue("offset", offset),
                this::commentRow);
    }

    public Optional<CommentRow> find(long commentId) {
        return first(jdbc.query(
                COMMENT_SELECT + " WHERE c.id = :id", new MapSqlParameterSource("id", commentId), this::commentRow));
    }

    /** 여러 댓글의 언급을 한 번에 읽는다(N+1 없음). 댓글별로 저장 순서({@code comment_mention.id})를 유지한다. */
    public List<MentionRow> mentions(Collection<Long> commentIds) {
        if (commentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT cm.comment_id, m.id AS member_id, m.status, m.nickname FROM comment_mention cm"
                        + " JOIN member m ON m.id = cm.mentioned_member_id"
                        + " WHERE cm.comment_id IN (:ids) ORDER BY cm.comment_id, cm.id",
                new MapSqlParameterSource("ids", commentIds),
                (rs, i) -> new MentionRow(
                        rs.getLong("comment_id"),
                        rs.getLong("member_id"),
                        rs.getString("status"),
                        rs.getString("nickname")));
    }

    private static final String COMMENT_SELECT =
            "SELECT c.id, c.member_id, m.status, m.nickname, m.profile_image_url, m.profile_image_key,"
                    + " c.content,"
                    + " c.deleted_at IS NOT NULL AS deleted, c.created_at"
                    + " FROM comment c JOIN member m ON m.id = c.member_id";

    private CommentRow commentRow(ResultSet rs, int rowNum) throws SQLException {
        return new CommentRow(
                rs.getLong("id"),
                rs.getLong("member_id"),
                rs.getString("status"),
                rs.getString("nickname"),
                profileImages.read(
                        rs.getLong("member_id"), rs.getString("profile_image_key"), rs.getString("profile_image_url")),
                rs.getString("content"),
                rs.getBoolean("deleted"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
