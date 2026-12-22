package com.agrihungry.challenge.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 챌린지 참여 SQL(CH-5·CH-6, V202612091000). SQL은 {@code mapper/challenge/ChallengeParticipationMapper.xml}. */
@Mapper
public interface ChallengeParticipationMapper {

    /** 참여 행. {@code quitAt}이 {@code null}이면 참여 중이다. */
    record ParticipationRow(long id, long challengeId, long memberId, LocalDateTime joinedAt, LocalDateTime quitAt) {}

    /** 회원 행을 공유 잠금으로 읽어 상태를 돌려준다. 탈퇴(배타 잠금)와 직렬화된다. 없으면 빈 값. */
    Optional<String> lockMemberStatus(@Param("memberId") long memberId);

    /**
     * 참여한다. 같은 (챌린지, 회원) 행이 있으면 새로 넣지 않고 그만둔 상태를 되살린다(재참여). 이미 참여 중이면 아무것도 바꾸지 않는다. 동시 요청도 제약 위반 없이 같은 한 행으로 모인다.
     */
    void upsertJoin(
            @Param("challengeId") long challengeId, @Param("memberId") long memberId, @Param("now") LocalDateTime now);

    Optional<ParticipationRow> select(@Param("challengeId") long challengeId, @Param("memberId") long memberId);

    /** 배타 잠금으로 읽는다. */
    Optional<ParticipationRow> lock(@Param("challengeId") long challengeId, @Param("memberId") long memberId);

    /** 참여 중인 행만 그만둔 상태로 바꾼다. @return 바뀐 행 수 */
    int markQuit(@Param("participationId") long participationId, @Param("now") LocalDateTime now);

    /** 탈퇴: 회원의 인증 사진 키. 지우기 전에 읽어 정리 대기열에 넣는다. */
    List<String> selectCheckinImageKeysByMember(@Param("memberId") long memberId);

    /** 탈퇴: 회원의 인증 행을 모두 지운다. 참여 행보다 먼저 지운다. */
    void deleteCheckinsByMember(@Param("memberId") long memberId);

    /** 탈퇴: 회원의 참여 행을 모두 지운다. */
    void deleteByMember(@Param("memberId") long memberId);
}
