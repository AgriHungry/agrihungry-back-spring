package com.agrihungry.challenge.mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 챌린지 인증 SQL(CH-8~CH-11, V202612091000). SQL은 {@code mapper/challenge/ChallengeCheckinMapper.xml}. */
@Mapper
public interface ChallengeCheckinMapper {

    /** 인증 한 행. 사진 URL을 만드는 데 스프링 빈이 필요해 서비스가 응답 모델로 바꾼다. */
    record CheckinRow(
            long id,
            LocalDate checkinDate,
            String memo,
            String imageKey,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /** 인증과 그 소유 참여. 본인 인증만 찾는다. */
    record OwnedCheckin(
            long id,
            long participationId,
            LocalDate checkinDate,
            String memo,
            String imageKey,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime quitAt) {}

    /** 오늘 인증을 넣는다. 같은 날 인증이 이미 있으면 {@link org.springframework.dao.DuplicateKeyException}이다. */
    void insert(
            @Param("key") ChallengeMapper.GeneratedKey key,
            @Param("participationId") long participationId,
            @Param("checkinDate") LocalDate checkinDate,
            @Param("memo") String memo,
            @Param("imageKey") String imageKey,
            @Param("now") LocalDateTime now);

    /** 그 참여의 오늘(날짜) 인증 수(0 또는 1). */
    long countOnDate(@Param("participationId") long participationId, @Param("checkinDate") LocalDate checkinDate);

    /** CH-8. 날짜 내림차순. */
    List<CheckinRow> selectByParticipation(@Param("participationId") long participationId);

    Optional<CheckinRow> selectById(@Param("checkinId") long checkinId);

    /** 이 챌린지에서 이 회원의 인증. 남의 인증·다른 챌린지의 인증은 찾지 않는다. */
    Optional<OwnedCheckin> selectOwned(
            @Param("checkinId") long checkinId,
            @Param("challengeId") long challengeId,
            @Param("memberId") long memberId);

    /** {@link #selectOwned}와 같되 인증 행을 배타 잠금으로 읽는다. */
    Optional<OwnedCheckin> lockOwned(
            @Param("checkinId") long checkinId,
            @Param("challengeId") long challengeId,
            @Param("memberId") long memberId);

    void update(
            @Param("checkinId") long checkinId,
            @Param("memo") String memo,
            @Param("imageKey") String imageKey,
            @Param("now") LocalDateTime now);

    void delete(@Param("checkinId") long checkinId);

    /**
     * CH-4. 그 챌린지의 모든 인증 사진 키를 삭제 대기열에 넣는다. {@code storage}는 사진이 들어 있는 저장소다({@code PUBLIC} = 이미지 저장소, {@code PRIVATE} = 게시글 이미지 저장소). 키 접두어가 이 서비스가 만든 것인 행만 넣는다. 같은 트랜잭션에서
     * {@link #clearImageKeysByChallenge}를 부른다.
     */
    void enqueueCleanupByChallenge(
            @Param("challengeId") long challengeId, @Param("storage") String storage, @Param("now") LocalDateTime now);

    /** CH-4. 그 챌린지의 인증 사진 연결을 끊는다. 인증 행·메모는 남는다. */
    void clearImageKeysByChallenge(@Param("challengeId") long challengeId, @Param("now") LocalDateTime now);
}
