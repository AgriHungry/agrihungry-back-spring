package com.agrihungry.post.repository;

import static com.agrihungry.post.repository.PostJdbcRepository.IMAGE_COLUMNS;
import static com.agrihungry.post.repository.PostJdbcRepository.IMAGE_MAPPER;

import com.agrihungry.post.repository.PostJdbcRepository.ImageRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 게시글 이미지 임시 업로드·삭제 대기열 SQL(P-3·P-9, V202612021000). 잠금 조회는 서비스 트랜잭션 안에서만 부른다.
 *
 * <p>잠금 순서는 게시글 쓰기와 같다: 회원 → 게시글 → 이미지 → 삭제 대기열.
 */
@Repository
@RequiredArgsConstructor
public class PostImageJdbcRepository {

    public enum CleanupReason {
        UPLOAD_PENDING,
        CANCELLED,
        DETACHED,
        EXPIRED
    }

    /** 작업자가 가져간 삭제 항목. */
    public record CleanupClaim(long id, String objectKey, int attempts) {}

    /** 공개 읽기 판정용: 이미지 행 + 첨부된 게시글이 살아 있는지. */
    public record ReadableImage(ImageRow image, boolean postLive) {}

    private final NamedParameterJdbcTemplate jdbc;

    // ---------------------------------------------------------------- 임시 업로드

    public long insertTemporary(
            long memberId,
            String objectKey,
            String contentType,
            int byteSize,
            LocalDateTime expiresAt,
            LocalDateTime now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                "INSERT INTO post_image (post_id, member_id, object_key, storage, content_type, byte_size, position,"
                        + " expires_at, created_at) VALUES (NULL, :memberId, :objectKey, 'PRIVATE', :contentType,"
                        + " :byteSize, NULL, :expiresAt, :now)",
                new MapSqlParameterSource()
                        .addValue("memberId", memberId)
                        .addValue("objectKey", objectKey)
                        .addValue("contentType", contentType)
                        .addValue("byteSize", byteSize)
                        .addValue("expiresAt", expiresAt)
                        .addValue("now", now),
                keys,
                new String[] {"id"});
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("post_image id was not generated");
        }
        return key.longValue();
    }

    public Optional<ImageRow> lock(long imageId) {
        return first(jdbc.query(
                "SELECT " + IMAGE_COLUMNS + " FROM post_image WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", imageId),
                IMAGE_MAPPER));
    }

    /** 잠금 없이 읽는다(미리보기·공개 읽기). 첨부된 게시글의 삭제 여부를 함께 본다. */
    public Optional<ReadableImage> readable(long imageId) {
        return first(jdbc.query(
                "SELECT i.id, i.post_id, i.member_id, i.object_key, i.storage, i.content_type, i.byte_size,"
                        + " i.position, i.expires_at, i.created_at,"
                        + " (p.id IS NOT NULL AND p.deleted_at IS NULL) AS post_live"
                        + " FROM post_image i LEFT JOIN post p ON p.id = i.post_id WHERE i.id = :id",
                new MapSqlParameterSource("id", imageId),
                (rs, i) -> new ReadableImage(IMAGE_MAPPER.mapRow(rs, i), rs.getBoolean("post_live"))));
    }

    /** 만료된 임시 업로드를 잠근다. 다른 작업자·첨부가 잡고 있는 행은 건너뛴다. */
    public List<ImageRow> lockExpiredTemporary(LocalDateTime now, int limit) {
        return jdbc.query(
                "SELECT " + IMAGE_COLUMNS + " FROM post_image WHERE post_id IS NULL AND expires_at <= :now"
                        + " ORDER BY expires_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource().addValue("now", now).addValue("limit", limit),
                IMAGE_MAPPER);
    }

    public void deleteImage(long imageId) {
        jdbc.update("DELETE FROM post_image WHERE id = :id", new MapSqlParameterSource("id", imageId));
    }

    // ---------------------------------------------------------------- 삭제 대기열

    /**
     * 객체 삭제를 기록한다. 같은 키가 이미 있으면 더 이른 처리 시각을 남긴다(멱등). 상태 전이와 같은 트랜잭션에서 부른다.
     *
     * @param dueAt 처리 가능 시각. 업로드 예약은 업로드 최대 시간보다 충분히 뒤로 둔다
     */
    public void enqueueCleanup(String objectKey, CleanupReason reason, LocalDateTime dueAt, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO post_image_cleanup (object_key, reason, attempts, next_attempt_at, created_at)"
                        + " VALUES (:key, :reason, 0, :dueAt, :now) AS n"
                        + " ON DUPLICATE KEY UPDATE next_attempt_at ="
                        + " LEAST(post_image_cleanup.next_attempt_at, n.next_attempt_at)",
                new MapSqlParameterSource()
                        .addValue("key", objectKey)
                        .addValue("reason", reason.name())
                        .addValue("dueAt", dueAt)
                        .addValue("now", now));
    }

    /**
     * 업로드 예약을 소비한다(임시 행 INSERT와 같은 트랜잭션). 작업자가 이미 가져갔으면({@code attempts > 0}) 0을 돌려주며, 호출자는 업로드를 실패로 처리해야 한다.
     */
    public int consumeUploadReservation(String objectKey) {
        return jdbc.update(
                "DELETE FROM post_image_cleanup WHERE object_key = :key AND reason = 'UPLOAD_PENDING' AND attempts = 0",
                new MapSqlParameterSource("key", objectKey));
    }

    /** 업로드 실패 후 예약을 바로 처리 가능하게 한다. 이미 소비됐으면(커밋된 업로드) 아무것도 바뀌지 않는다. */
    public void makeUploadReservationDue(String objectKey, LocalDateTime now) {
        jdbc.update(
                "UPDATE post_image_cleanup SET next_attempt_at = :now"
                        + " WHERE object_key = :key AND reason = 'UPLOAD_PENDING' AND attempts = 0",
                new MapSqlParameterSource().addValue("key", objectKey).addValue("now", now));
    }

    public List<CleanupClaim> lockDueCleanup(LocalDateTime now, int limit) {
        return jdbc.query(
                "SELECT id, object_key, attempts FROM post_image_cleanup WHERE next_attempt_at <= :now"
                        + " ORDER BY next_attempt_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
                new MapSqlParameterSource().addValue("now", now).addValue("limit", limit),
                (rs, i) -> new CleanupClaim(rs.getLong("id"), rs.getString("object_key"), rs.getInt("attempts")));
    }

    /**
     * 같은 키를 참조하는 이미지 행이 있으면 그 객체는 지우면 안 된다. REPEATABLE READ 스냅샷이 아니라 최신 커밋을 보도록 잠금 읽기({@code FOR SHARE})로 확인한다.
     */
    public boolean isReferenced(String objectKey) {
        return !jdbc.queryForList(
                        "SELECT 1 FROM post_image WHERE object_key = :key LIMIT 1 FOR SHARE",
                        new MapSqlParameterSource("key", objectKey),
                        Integer.class)
                .isEmpty();
    }

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    public void claimCleanup(long id, LocalDateTime leaseUntil) {
        jdbc.update(
                "UPDATE post_image_cleanup SET attempts = attempts + 1, next_attempt_at = :lease WHERE id = :id",
                new MapSqlParameterSource().addValue("id", id).addValue("lease", leaseUntil));
    }

    public void deleteCleanup(long id) {
        jdbc.update("DELETE FROM post_image_cleanup WHERE id = :id", new MapSqlParameterSource("id", id));
    }

    public void recordCleanupFailure(long id, String error, LocalDateTime nextAttemptAt) {
        jdbc.update(
                "UPDATE post_image_cleanup SET last_error = :error, next_attempt_at = :next WHERE id = :id",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("error", error.length() > 255 ? error.substring(0, 255) : error)
                        .addValue("next", nextAttemptAt));
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}
