package com.agrihungry.member.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 탈퇴 회원 개인정보 정리(SCRUM-143)의 SQL. 여러 도메인의 표를 회원 한 명 단위로 지우거나 비운다. 무엇을 지우고 무엇을 남기는지는
 * docs/db/member-withdrawal-purge.md. SQL은 {@code mapper/member/MemberPurgeMapper.xml}.
 *
 * <p>{@link #lockDue} 뒤의 문장은 그 잠금을 쥔 같은 트랜잭션에서만 부른다.
 */
@Mapper
public interface MemberPurgeMapper {

    /**
     * 잠근 정리 대상.
     *
     * @param profileImageKey 남아 있는 프로필 이미지 키. 없으면 {@code null}
     */
    record Target(long memberId, String profileImageKey) {}

    /** 정리 대상 회원 id(탈퇴가 오래된 순, 최대 {@code limit}명). 잠그지 않는다. */
    List<Long> selectDueIds(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /** 회원 행을 잠그고 대상인지 다시 확인한다. 이미 정리했거나 대상이 아니면 빈 값. */
    Optional<Target> lockDue(@Param("memberId") long memberId, @Param("cutoff") LocalDateTime cutoff);

    int deleteSocialAccounts(@Param("memberId") long memberId);

    int deleteProviderRevocations(@Param("memberId") long memberId);

    /** 이 회원이 <b>받은</b> 알림. 이 회원이 행위자인 알림은 남긴다. */
    int deleteReceivedNotifications(@Param("memberId") long memberId);

    /** {@link #deleteWatchGroups}보다 먼저 부른다(FK). */
    int deleteWatchItems(@Param("memberId") long memberId);

    int deleteWatchGroups(@Param("memberId") long memberId);

    /** 조회 행은 남겨 조회수를 유지하고, 회원 연결만 회원과 무관한 난수 비회원 값으로 바꾼다. */
    int unlinkDailyViews(@Param("memberId") long memberId);

    int clearAiContent(@Param("memberId") long memberId);

    int clearCardDisplay(@Param("memberId") long memberId, @Param("now") LocalDateTime now);

    /** 회원 행의 식별정보를 자리표시 값으로 바꾸고 {@code purged_at}을 남긴다. */
    int anonymizeMember(
            @Param("memberId") long memberId, @Param("nickname") String nickname, @Param("now") LocalDateTime now);
}
