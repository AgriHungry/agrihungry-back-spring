package com.agrihungry.post.repository;

import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 좋아요(P-7·P-8) SQL. W15 {@code post_like}를 그대로 쓰며 개수는 비정규화 없이 행을 센다. 잠금 조회는 서비스가 연 쓰기 트랜잭션 안에서만 호출한다.
 */
@Repository
@RequiredArgsConstructor
public class PostLikeJdbcRepository {

    private final NamedParameterJdbcTemplate jdbc;

    /** 회원 상태를 공유 잠금으로 읽는다. 없으면 {@code null}. */
    public String lockMemberStatus(long memberId) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM member WHERE id = :id FOR SHARE",
                new MapSqlParameterSource("id", memberId),
                String.class);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 삭제되지 않은 게시글 행을 공유 잠금으로 확인한다. 진행 중인 게시글 삭제({@code FOR UPDATE})가 끝날 때까지 기다린다. */
    public boolean lockLivePost(long postId) {
        return !jdbc.queryForList(
                        "SELECT id FROM post WHERE id = :id AND deleted_at IS NULL FOR SHARE",
                        new MapSqlParameterSource("id", postId),
                        Long.class)
                .isEmpty();
    }

    /** 중복이면 {@code uk_post_like_post_member} 위반으로 {@code DuplicateKeyException}이다. */
    public void insert(long postId, long memberId, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO post_like (post_id, member_id, created_at) VALUES (:postId, :memberId, :now)",
                new MapSqlParameterSource()
                        .addValue("postId", postId)
                        .addValue("memberId", memberId)
                        .addValue("now", now));
    }

    public int delete(long postId, long memberId) {
        return jdbc.update(
                "DELETE FROM post_like WHERE post_id = :postId AND member_id = :memberId",
                new MapSqlParameterSource().addValue("postId", postId).addValue("memberId", memberId));
    }

    /** 탈퇴(M-6): 이 회원이 누른 좋아요를 모두 hard delete한다. 이 회원의 글이 받은 다른 회원의 좋아요는 남는다. */
    public void deleteAllByMember(long memberId) {
        jdbc.update(
                "DELETE FROM post_like WHERE member_id = :memberId", new MapSqlParameterSource("memberId", memberId));
    }

    /** P-1·P-2 요약·상세의 {@code like_count} 서브쿼리와 같은 정의. */
    public long count(long postId) {
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM post_like WHERE post_id = :postId",
                new MapSqlParameterSource("postId", postId),
                Long.class);
        return total == null ? 0 : total;
    }
}
