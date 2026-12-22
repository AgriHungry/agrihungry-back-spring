package com.agrihungry.challenge.service;

import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeDetail;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper.ChallengeState;
import com.agrihungry.challenge.mapper.ChallengeParticipationMapper;
import com.agrihungry.challenge.mapper.ChallengeParticipationMapper.ParticipationRow;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.post.domain.Viewer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 챌린지 참여·그만두기(CH-5·CH-6). 잠금 순서는 회원(공유) → 챌린지(공유) → 참여(배타)이며, 탈퇴({@code MemberWithdrawalService})의 회원 배타 잠금과 직렬화된다.
 *
 * <ul>
 *   <li>참여는 종료일까지(시작 전 포함) 가능하다. 종료 뒤는 409 {@code CHALLENGE_ENDED}. 이미 참여 중이면 그대로 200. 그만둔 뒤 다시 참여하면 같은 참여 행을 되살려 이전 인증 기록을 잇는다.
 *       동시 참여는 {@code INSERT ... ON DUPLICATE KEY UPDATE}로 한 행에 모이므로 유니크 제약 위반이 응답까지 오지 않는다.
 *   <li>그만두기는 참여 중인 회원만(아니면 404 {@code CHALLENGE_NOT_JOINED}), 종료 전에만(아니면 409 {@code CHALLENGE_ENDED}) 한다. 종료 판정을 먼저 한다.
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ChallengeParticipationService {

    private final ChallengeMapper challenges;
    private final ChallengeParticipationMapper participations;
    private final ChallengeQueryService queries;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** CH-5. */
    public ChallengeDetail join(Viewer viewer, long challengeId) {
        tx.executeWithoutResult(status -> {
            requireActiveMember(viewer.memberId());
            ChallengeState challenge = requireChallenge(challengeId);
            if (LocalDate.now(clock).isAfter(challenge.endDate())) {
                throw new BusinessException(ErrorCode.CHALLENGE_ENDED);
            }
            participations.upsertJoin(challengeId, viewer.memberId(), now());
        });
        return queries.detail(challengeId, viewer);
    }

    /** CH-6. */
    public void quit(long memberId, long challengeId) {
        tx.executeWithoutResult(status -> {
            requireActiveMember(memberId);
            ChallengeState challenge = requireChallenge(challengeId);
            if (LocalDate.now(clock).isAfter(challenge.endDate())) {
                throw new BusinessException(ErrorCode.CHALLENGE_ENDED);
            }
            ParticipationRow row = participations
                    .lock(challengeId, memberId)
                    .filter(found -> found.quitAt() == null)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_JOINED));
            participations.markQuit(row.id(), now());
        });
    }

    private void requireActiveMember(long memberId) {
        if (!"ACTIVE".equals(participations.lockMemberStatus(memberId).orElse(null))) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
    }

    private ChallengeState requireChallenge(long challengeId) {
        return challenges
                .lockShared(challengeId)
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
