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
 * 프로필 이미지 객체 삭제 대기열 SQL(V202612041000). 잠금 조회는 서비스 트랜잭션 안에서만 부른다.
 *
 * <p>기록 트랜잭션의 잠금 순서는 회원 → 삭제 대기열이다. 작업자는 대기열을 잠근 채 회원 행을 <b>잠그지 않고</b> 읽어 반대 순서의 대기를 만들지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class ProfileImageCleanupJdbcRepository {

    public record PendingDelete(long id, long memberId, String objectKey, int attempts) {}

    private static final String SELECT = "SELECT id, member_id, object_key, attempts FROM profile_image_cleanup";

    private static final RowMapper<PendingDelete> MAPPER = (rs, i) -> new PendingDelete(
            rs.getLong("id"), rs.getLong("member_id"), rs.getString("object_key"), rs.getInt("attempts"));

    private final NamedParameterJdbcTemplate jdbc;

    /** 삭제할 객체를 바로 처리 가능하게 기록한다. 같은 키가 이미 있으면 더 이른 처리 시각을 남긴다(멱등). */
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

    public List<PendingDelete> lockDue(LocalDateTime now, int limit) {
        return jdbc.query(
                SELECT + " WHERE next_attempt_at <= :now ORDER BY next_attempt_at, id LIMIT :limit"
                        + " FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource().addValue("now", now).addValue("limit", limit),
                MAPPER);
    }

    /** 처리 시각이 된 한 키의 항목. 다른 작업자가 잡고 있으면 빈 값이다. */
    public Optional<PendingDelete> lockDueByKey(String objectKey, LocalDateTime now) {
        return jdbc
                .query(
                        SELECT + " WHERE object_key = :key AND next_attempt_at <= :now FOR UPDATE SKIP LOCKED",
                        new MapSqlParameterSource().addValue("key", objectKey).addValue("now", now),
                        MAPPER)
                .stream()
                .findFirst();
    }

    /**
     * 그 회원의 현재 이미지 키인지. 잠그지 않는다: 대기열 항목은 연결 해제와 같은 트랜잭션에서 커밋되고 키(UUID)는 다시 연결되지 않으므로, 항목이 보인 뒤의 읽기는 해제 이후
     * 상태다.
     */
    public boolean isCurrentImage(long memberId, String objectKey) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM member WHERE id = :memberId AND profile_image_key = :key",
                        new MapSqlParameterSource()
                                .addValue("memberId", memberId)
                                .addValue("key", objectKey),
                        Integer.class)
                .isEmpty();
    }

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    public void claim(long id, LocalDateTime leaseUntil) {
        jdbc.update(
                "UPDATE profile_image_cleanup SET attempts = attempts + 1, next_attempt_at = :lease WHERE id = :id",
                new MapSqlParameterSource().addValue("id", id).addValue("lease", leaseUntil));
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
}
