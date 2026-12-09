package com.agrihungry.challenge.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 챌린지 이미지 객체 삭제 대기열 SQL(V202612091000). 기록은 연결을 끊는 트랜잭션에서, 가져가기(잠금 조회 + 임대)는 별도의 짧은 트랜잭션에서 부른다. SQL은
 * {@code mapper/challenge/ChallengeImageCleanupMapper.xml}. 구조는 {@code ProfileImageCleanupMapper}와 같다.
 */
@Mapper
public interface ChallengeImageCleanupMapper {

    /** 삭제 대기 항목. {@code attempts}는 조회 시점 값이다. */
    record Entry(long id, String storage, String objectKey, int attempts) {}

    /** 객체 삭제를 기록한다. 같은 키가 이미 있으면 더 이른 처리 시각을 남긴다(멱등). */
    void enqueue(
            @Param("storage") String storage, @Param("objectKey") String objectKey, @Param("now") LocalDateTime now);

    /** 이 키의 항목이 처리 시각이 됐고 다른 작업자가 잡고 있지 않으면 잠근다. */
    Optional<Entry> lockDue(@Param("objectKey") String objectKey, @Param("now") LocalDateTime now);

    /**
     * 처리 시각이 가장 이른 항목 하나를 잠근다. 다른 작업자가 잡은 행은 건너뛴다.
     *
     * @param storages 저장소가 설정된 종류({@code PUBLIC}·{@code PRIVATE}). 비어 있으면 안 된다
     */
    Optional<Entry> lockNextDue(@Param("now") LocalDateTime now, @Param("storages") List<String> storages);

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    void claim(@Param("id") long id, @Param("leaseUntil") LocalDateTime leaseUntil);

    void delete(@Param("id") long id);

    /** 실패 원인(255자까지)과 다음 시도 시각을 남긴다. */
    default void recordFailure(long id, String error, LocalDateTime nextAttemptAt) {
        updateFailure(id, error.length() > 255 ? error.substring(0, 255) : error, nextAttemptAt);
    }

    /** {@link #recordFailure} 전용. 직접 부르지 않는다. */
    void updateFailure(
            @Param("id") long id, @Param("error") String error, @Param("nextAttemptAt") LocalDateTime nextAttemptAt);
}
