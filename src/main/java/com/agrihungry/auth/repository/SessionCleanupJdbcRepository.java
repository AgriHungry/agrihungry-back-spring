package com.agrihungry.auth.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 탈퇴 회원의 Redis 세션 정리 대기열 SQL(V202612041600). 기록은 탈퇴 트랜잭션에서, 가져가기(잠금 조회 + 임대)는 별도의 짧은 트랜잭션에서 부른다.
 *
 * <p>잠금 순서: 회원 → 정리 대기열. 가져가기 트랜잭션은 대기열만 잠그며 회원 행을 기다리지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class SessionCleanupJdbcRepository {

    /** 정리 대기 항목. {@code attempts}는 조회 시점 값이다. */
    public record Entry(long id, long memberId, int attempts) {}

    private static final String COLUMNS = "id, member_id, attempts";

    private static final RowMapper<Entry> MAPPER =
            (rs, i) -> new Entry(rs.getLong("id"), rs.getLong("member_id"), rs.getInt("attempts"));

    private final NamedParameterJdbcTemplate jdbc;

    /** 정리 의도를 기록한다. 회원당 한 행이며 이미 있으면 더 이른 처리 시각을 남긴다(멱등). */
    public void enqueue(long memberId, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO auth_session_cleanup (member_id, attempts, next_attempt_at, created_at)"
                        + " VALUES (:memberId, 0, :now, :now) AS n"
                        + " ON DUPLICATE KEY UPDATE next_attempt_at ="
                        + " LEAST(auth_session_cleanup.next_attempt_at, n.next_attempt_at)",
                new MapSqlParameterSource().addValue("memberId", memberId).addValue("now", now));
    }

    /** 이 회원의 항목이 처리 시각이 됐고 다른 작업자가 잡고 있지 않으면 잠근다. */
    public Optional<Entry> lockDue(long memberId, LocalDateTime now) {
        return first(jdbc.query(
                "SELECT " + COLUMNS
                        + " FROM auth_session_cleanup WHERE member_id = :memberId AND next_attempt_at <= :now"
                        + " FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource().addValue("memberId", memberId).addValue("now", now),
                MAPPER));
    }

    /** 처리 시각이 가장 이른 항목 하나를 잠근다. 다른 작업자가 잡은 행은 건너뛴다. */
    public Optional<Entry> lockNextDue(LocalDateTime now) {
        return first(jdbc.query(
                "SELECT " + COLUMNS + " FROM auth_session_cleanup WHERE next_attempt_at <= :now"
                        + " ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource("now", now),
                MAPPER));
    }

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    public void claim(long id, LocalDateTime leaseUntil) {
        jdbc.update(
                "UPDATE auth_session_cleanup SET attempts = attempts + 1, next_attempt_at = :lease WHERE id = :id",
                new MapSqlParameterSource().addValue("id", id).addValue("lease", leaseUntil));
    }

    /** 한 묶음을 처리했고 세션이 남았다. 임대를 풀고 실패 횟수를 비워 바로 이어서 처리할 수 있게 한다. */
    public void release(long id, LocalDateTime now) {
        jdbc.update(
                "UPDATE auth_session_cleanup SET attempts = 0, last_error = NULL, next_attempt_at = :now WHERE id = :id",
                new MapSqlParameterSource().addValue("id", id).addValue("now", now));
    }

    public void recordFailure(long id, String error, LocalDateTime nextAttemptAt) {
        jdbc.update(
                "UPDATE auth_session_cleanup SET last_error = :error, next_attempt_at = :next WHERE id = :id",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("error", error.length() > 255 ? error.substring(0, 255) : error)
                        .addValue("next", nextAttemptAt));
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM auth_session_cleanup WHERE id = :id", new MapSqlParameterSource("id", id));
    }

    /** 회원이 지금 활성인지. 활성 회원의 세션은 정리 대상이 아니다. */
    public boolean isActiveMember(long memberId) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE id = :memberId AND status = 'ACTIVE'",
                        new MapSqlParameterSource("memberId", memberId),
                        Integer.class)
                .isEmpty();
    }

    private static Optional<Entry> first(List<Entry> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
