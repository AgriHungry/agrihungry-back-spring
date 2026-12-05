package com.agrihungry.post.mapper;

import com.agrihungry.post.mapper.PostMapper.ImageRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 게시글 이미지 임시 업로드·삭제 대기열 SQL(P-3·P-9, V202612021000). 잠금 조회는 서비스 트랜잭션 안에서만 부른다. SQL은 {@code mapper/post/PostImageMapper.xml}.
 *
 * <p>잠금 순서는 게시글 쓰기와 같다: 회원 → 게시글 → 이미지 → 삭제 대기열.
 */
@Mapper
public interface PostImageMapper {

    enum CleanupReason {
        UPLOAD_PENDING,
        CANCELLED,
        DETACHED,
        EXPIRED
    }

    /** 작업자가 가져간 삭제 항목. */
    record CleanupClaim(long id, String objectKey, int attempts) {}

    /** 공개 읽기 판정용: 이미지 행 + 첨부된 게시글이 살아 있는지. */
    record ReadableImage(ImageRow image, boolean postLive) {}

    /** {@link #insertTemporary}의 파라미터. {@code useGeneratedKeys}가 {@code id}를 써 넣는다. */
    @Getter
    @RequiredArgsConstructor
    final class NewTemporaryImage {
        private final long memberId;
        private final String objectKey;
        private final String contentType;
        private final int byteSize;
        private final LocalDateTime expiresAt;
        private final LocalDateTime now;

        @Setter
        private Long id;
    }

    // ---------------------------------------------------------------- 임시 업로드

    /** @return 생성된 이미지 ID */
    default long insertTemporary(
            long memberId,
            String objectKey,
            String contentType,
            int byteSize,
            LocalDateTime expiresAt,
            LocalDateTime now) {
        NewTemporaryImage image = new NewTemporaryImage(memberId, objectKey, contentType, byteSize, expiresAt, now);
        insertTemporaryRow(image);
        if (image.getId() == null) {
            throw new IllegalStateException("post_image id was not generated");
        }
        return image.getId();
    }

    /** {@link #insertTemporary} 전용. 직접 부르지 않는다. */
    void insertTemporaryRow(@Param("image") NewTemporaryImage image);

    Optional<ImageRow> lock(@Param("imageId") long imageId);

    /** 잠금 없이 읽는다(미리보기·공개 읽기). 첨부된 게시글의 삭제 여부를 함께 본다. */
    Optional<ReadableImage> readable(@Param("imageId") long imageId);

    /** 만료된 임시 업로드를 잠근다. 다른 작업자·첨부가 잡고 있는 행은 건너뛴다. */
    List<ImageRow> lockExpiredTemporary(@Param("now") LocalDateTime now, @Param("limit") int limit);

    void deleteImage(@Param("imageId") long imageId);

    // ---------------------------------------------------------------- 삭제 대기열

    /**
     * 객체 삭제를 기록한다. 같은 키가 이미 있으면 더 이른 처리 시각을 남긴다(멱등). 상태 전이와 같은 트랜잭션에서 부른다.
     *
     * @param dueAt 처리 가능 시각. 업로드 예약은 업로드 최대 시간보다 충분히 뒤로 둔다
     */
    void enqueueCleanup(
            @Param("objectKey") String objectKey,
            @Param("reason") CleanupReason reason,
            @Param("dueAt") LocalDateTime dueAt,
            @Param("now") LocalDateTime now);

    /**
     * 업로드 예약을 소비한다(임시 행 INSERT와 같은 트랜잭션). 작업자가 이미 가져갔으면({@code attempts > 0}) 0을 돌려주며, 호출자는 업로드를 실패로 처리해야 한다.
     */
    int consumeUploadReservation(@Param("objectKey") String objectKey);

    /** 업로드 실패 후 예약을 바로 처리 가능하게 한다. 이미 소비됐으면(커밋된 업로드) 아무것도 바뀌지 않는다. */
    void makeUploadReservationDue(@Param("objectKey") String objectKey, @Param("now") LocalDateTime now);

    List<CleanupClaim> lockDueCleanup(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 같은 키를 참조하는 이미지 행이 있으면 그 객체는 지우면 안 된다. REPEATABLE READ 스냅샷이 아니라 최신 커밋을 보도록 잠금 읽기({@code FOR SHARE})로 확인한다.
     */
    default boolean isReferenced(String objectKey) {
        return selectReferenceForShare(objectKey) != null;
    }

    /** {@link #isReferenced} 전용. 참조 행이 없으면 {@code null}. 직접 부르지 않는다. */
    Integer selectReferenceForShare(@Param("objectKey") String objectKey);

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    void claimCleanup(@Param("id") long id, @Param("leaseUntil") LocalDateTime leaseUntil);

    void deleteCleanup(@Param("id") long id);

    /** {@code error}는 열 길이(255자)에 맞춰 자른다. */
    default void recordCleanupFailure(long id, String error, LocalDateTime nextAttemptAt) {
        updateCleanupFailure(id, error.length() > 255 ? error.substring(0, 255) : error, nextAttemptAt);
    }

    /** {@link #recordCleanupFailure} 전용. 직접 부르지 않는다. */
    void updateCleanupFailure(
            @Param("id") long id, @Param("error") String error, @Param("nextAttemptAt") LocalDateTime nextAttemptAt);
}
