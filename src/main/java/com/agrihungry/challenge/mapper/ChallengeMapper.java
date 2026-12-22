package com.agrihungry.challenge.mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 챌린지 SQL(CH-1~CH-5, CH-7, V202612091000). SQL은 {@code mapper/challenge/ChallengeMapper.xml}.
 *
 * <p>목록·상세는 한 문장으로 참여자 수와 내 참여(인증 수·오늘 인증 여부)까지 계산한다(행마다 따로 조회하지 않는다). 참여자 수는 그만두지 않은 활성 회원 수다.
 *
 * <p>잠금 순서(탈퇴 {@code MemberWithdrawalService}와 같은 방향): 회원 → 챌린지 → 참여 → 인증.
 */
@Mapper
public interface ChallengeMapper {

    /** 생성한 ID를 받는 자리. */
    class GeneratedKey {
        private Long id;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }
    }

    /**
     * 목록·상세 한 행의 원본 열. {@code myParticipationId}가 {@code null}이면 보는 사람은 참여한 적이 없다(게스트 포함).
     * 이미지 URL을 만드는 데 스프링 빈이 필요해 {@code ChallengeQueryService}가 응답 모델로 바꾼다.
     */
    record ChallengeRow(
            long id,
            String type,
            String title,
            String description,
            String imageKey,
            LocalDate startDate,
            LocalDate endDate,
            int goalCount,
            LocalDateTime createdAt,
            LocalDateTime deletedAt,
            long participantCount,
            Long myParticipationId,
            LocalDateTime myJoinedAt,
            LocalDateTime myQuitAt,
            int myCheckinCount,
            boolean myCheckedInToday) {}

    /** 쓰기 검증용 최소 열. */
    record ChallengeState(
            long id, LocalDate startDate, LocalDate endDate, int goalCount, String imageKey, LocalDateTime deletedAt) {}

    /** 새 챌린지 행을 넣고 {@code key}에 ID를 채운다. 유형은 CHECKIN이다. */
    void insertCheckin(
            @Param("key") GeneratedKey key,
            @Param("title") String title,
            @Param("description") String description,
            @Param("imageKey") String imageKey,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate,
            @Param("goalCount") int goalCount,
            @Param("createdBy") long createdBy,
            @Param("now") LocalDateTime now);

    /** 삭제된 챌린지도 읽는다(호출자가 {@code deletedAt}을 본다). */
    Optional<ChallengeRow> selectOne(
            @Param("challengeId") long challengeId, @Param("viewerId") Long viewerId, @Param("today") LocalDate today);

    /**
     * CH-2. 삭제되지 않은 챌린지만. {@code status}가 {@code null}이면 전체. 시작일 내림차순, ID 내림차순.
     *
     * @param status {@code UPCOMING}·{@code ONGOING}·{@code ENDED} 또는 {@code null}
     */
    List<ChallengeRow> selectPage(
            @Param("viewerId") Long viewerId,
            @Param("today") LocalDate today,
            @Param("status") String status,
            @Param("offset") long offset,
            @Param("limit") int limit);

    long countPage(@Param("today") LocalDate today, @Param("status") String status);

    /** CH-7. 내가 참여한 적 있는(그만둔 것 포함) 챌린지. 삭제된 것도 포함한다. 시작일 내림차순, ID 내림차순. */
    List<ChallengeRow> selectMyPage(
            @Param("memberId") long memberId,
            @Param("today") LocalDate today,
            @Param("offset") long offset,
            @Param("limit") int limit);

    long countMy(@Param("memberId") long memberId);

    /** 대표 이미지 전달용 최소 조회. 삭제되지 않은 챌린지의 대표 이미지 키(없으면 빈 값). */
    Optional<String> selectCoverKey(@Param("challengeId") long challengeId);

    /** 쓰기 트랜잭션에서 공유 잠금으로 읽는다. 삭제된 것도 읽는다. */
    Optional<ChallengeState> lockShared(@Param("challengeId") long challengeId);

    /** CH-4. 배타 잠금으로 읽는다. 삭제된 것도 읽는다. */
    Optional<ChallengeState> lockExclusive(@Param("challengeId") long challengeId);

    /** CH-4. soft delete하고 대표 이미지 연결을 끊는다. */
    void markDeleted(@Param("challengeId") long challengeId, @Param("now") LocalDateTime now);

    /** 대표 이미지·인증 사진의 현재 참조 여부(정리 작업이 지워도 되는지 확인). 참조 중이면 지우면 안 된다. */
    default boolean isImageKeyReferenced(String objectKey) {
        return selectKeyReference(objectKey) != null;
    }

    /** {@link #isImageKeyReferenced} 전용. 참조하지 않으면 {@code null}. 직접 부르지 않는다. */
    Integer selectKeyReference(@Param("objectKey") String objectKey);
}
