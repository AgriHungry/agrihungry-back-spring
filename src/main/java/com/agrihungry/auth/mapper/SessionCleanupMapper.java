package com.agrihungry.auth.mapper;

import java.time.LocalDateTime;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 탈퇴 회원의 Redis 세션 정리 대기열 SQL(V202612041600). 기록은 탈퇴 트랜잭션에서, 가져가기(잠금 조회 + 임대)는 별도의 짧은 트랜잭션에서 부른다. SQL은
 * {@code mapper/auth/SessionCleanupMapper.xml}.
 *
 * <p>잠금 순서: 회원 → 정리 대기열. 가져가기 트랜잭션은 대기열만 잠그며 회원 행을 기다리지 않는다.
 */
@Mapper
public interface SessionCleanupMapper {

    /** 정리 대기 항목. {@code attempts}는 조회 시점 값이다. */
    record Entry(long id, long memberId, int attempts) {}

    /** 정리 의도를 기록한다. 회원당 한 행이며 이미 있으면 더 이른 처리 시각을 남긴다(멱등). */
    void enqueue(@Param("memberId") long memberId, @Param("now") LocalDateTime now);

    /** 이 회원의 항목이 처리 시각이 됐고 다른 작업자가 잡고 있지 않으면 잠근다. */
    Optional<Entry> lockDue(@Param("memberId") long memberId, @Param("now") LocalDateTime now);

    /** 처리 시각이 가장 이른 항목 하나를 잠근다. 다른 작업자가 잡은 행은 건너뛴다. */
    Optional<Entry> lockNextDue(@Param("now") LocalDateTime now);

    /** 가져간 항목의 시도 횟수를 올리고 임대 시각까지 다른 작업자가 가져가지 못하게 미룬다. */
    void claim(@Param("id") long id, @Param("leaseUntil") LocalDateTime leaseUntil);

    /** 한 묶음을 처리했고 세션이 남았다. 임대를 풀고 실패 횟수를 비워 바로 이어서 처리할 수 있게 한다. */
    void release(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 실패 원인(255자까지)과 다음 시도 시각을 남긴다. */
    default void recordFailure(long id, String error, LocalDateTime nextAttemptAt) {
        updateFailure(id, error.length() > 255 ? error.substring(0, 255) : error, nextAttemptAt);
    }

    /** {@link #recordFailure} 전용. 직접 부르지 않는다. */
    void updateFailure(
            @Param("id") long id, @Param("error") String error, @Param("nextAttemptAt") LocalDateTime nextAttemptAt);

    void delete(@Param("id") long id);

    /** 회원이 지금 활성인지. 활성 회원의 세션은 정리 대상이 아니다. */
    default boolean isActiveMember(long memberId) {
        return selectActiveMember(memberId) != null;
    }

    /** {@link #isActiveMember} 전용. 없거나 비활성이면 {@code null}. 직접 부르지 않는다. */
    Integer selectActiveMember(@Param("memberId") long memberId);
}
