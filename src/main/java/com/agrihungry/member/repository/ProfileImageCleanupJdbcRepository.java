package com.agrihungry.member.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 프로필 이미지 이전 객체 삭제 대기열 SQL(V202612041000). 기록은 회원 행을 바꾸는 트랜잭션에서, 가져가기(잠금 조회 + 임대)는 별도의 짧은 트랜잭션에서 부른다.
 *
 * <p>잠금 순서: 회원 → 삭제 대기열. 가져가기 트랜잭션은 대기열만 잠그며 회원 행을 기다리지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class ProfileImageCleanupJdbcRepository {

    /** 삭제 대기 항목. {@code attempts}는 조회 시점 값이다. */
    public record Entry(long id, long memberId, String objectKey, int attempts) {}

    private static final String COLUMNS = "id, member_id, object_key, attempts";

    private static final RowMapper<Entry> MAPPER = (rs, i) ->
            new Entry(rs.getLong("id"), rs.getLong("member_id"), rs.getString("object_key"), rs.getInt("attempts"));

    private final NamedParameterJdbcTemplate jdbc;

    /** 객체 삭제를 기록한다. 같은 키가 이미 있으면 더 이른 처리 시각을 남긴다(멱등). */
    public void enqueue(long memberId, String objectKey, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO profile_image_cleanup (member_id, object_key, attempts, next_attempt_at, created_at)"
                        + " VALUES (:memberId, :key, 0, :now, :now) AS n"
                        + " ON DUPLICATE KEY UPDATE next_attempt_at ="
                        + " LEAST(profile_image_cleanup.next_attempt_at, n.next_attempt_at)",
                new MapSqlParameterSource()
                        .addValue("memberId", memberId)
                        .addValue("key", objectKey)
                        .addValue("now", now));
    }

    /** 이 키의 항목이 처리 시각이 됐고 다른 작업자가 잡고 있지 않으면 잠근다. */
    public Optional<Entry> lockDue(String objectKey, LocalDateTime now) {
        return first(jdbc.query(
                "SELECT " + COLUMNS + " FROM profile_image_cleanup WHERE object_key = :key AND next_attempt_at <= :now"
                        + " FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource().addValue("key", objectKey).addValue("now", now),
                MAPPER));
    }

    /** 처리 시각이 가장 이른 항목 하나를 잠근다. 다른 작업자가 잡은 행은 건너뛴다. */
    public Optional<Entry> lockNextDue(LocalDateTime now) {
        return first(jdbc.query(
                "SELECT " + COLUMNS + " FROM profile_image_cleanup WHERE next_attempt_at <= :now"
                        + " ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource("now", now),
                MAPPER));
    }

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    public void claim(long id, LocalDateTime leaseUntil) {
        jdbc.update(
                "UPDATE profile_image_cleanup SET attempts = attempts + 1, next_attempt_at = :lease WHERE id = :id",
                new MapSqlParameterSource().addValue("id", id).addValue("lease", leaseUntil));
    }

    /** 회원이 지금 이 객체를 프로필 이미지로 가리키는지(회원 상태 무관). 가리키면 지우면 안 된다. */
    public boolean isReferenced(long memberId, String objectKey) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE id = :memberId AND profile_image_key = :key",
                        new MapSqlParameterSource()
                                .addValue("memberId", memberId)
                                .addValue("key", objectKey),
                        Integer.class)
                .isEmpty();
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM profile_image_cleanup WHERE id = :id", new MapSqlParameterSource("id", id));
    }

    public void recordFailure(long id, String error, LocalDateTime nextAttemptAt) {
        jdbc.update(
                "UPDATE profile_image_cleanup SET last_error = :error, next_attempt_at = :next WHERE id = :id",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("error", error.length() > 255 ? error.substring(0, 255) : error)
                        .addValue("next", nextAttemptAt));
    }

    private static Optional<Entry> first(List<Entry> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
