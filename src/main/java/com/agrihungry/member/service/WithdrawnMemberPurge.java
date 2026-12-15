package com.agrihungry.member.service;

import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.config.WithdrawalPurgeProperties;
import com.agrihungry.member.mapper.MemberPurgeMapper;
import com.agrihungry.member.mapper.MemberPurgeMapper.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴한 지 보관 기간이 지난 회원의 개인정보를 지운다(SCRUM-143, docs/db/member-withdrawal-purge.md). <b>되돌릴 수 없다.</b> 기본 꺼짐.
 *
 * <ul>
 *   <li><b>대상</b>: {@code WITHDRAWN}이고 {@code withdrawn_at < 지금 - 보관 기간}이며 {@code purged_at}이 없는 회원. 정확히 보관 기간이 된 회원은 다음 실행까지 남는다.
 *   <li><b>회원마다 한 트랜잭션</b>: 회원 행 {@code FOR UPDATE} → 대상 재확인 → 정리 → {@code purged_at}. 겹쳐 실행해도 나중 쪽은 재확인에서 건너뛴다.
 *   <li><b>커넥션</b>: 이 메서드는 동기화만 켜진 범위라 매퍼 호출을 모두 짧은 트랜잭션 안에서 한다({@code docs/db/mybatis.md} 9.1). 대상 조회도 그렇다. 객체 저장소 삭제는
 *       트랜잭션 밖이다.
 *   <li><b>실패</b>: 그 회원의 변경만 롤백하고 다음 회원을 계속한다. {@code purged_at}이 없으므로 다음 실행에서 다시 시도한다.
 *   <li><b>로그</b>: 수·회원 번호·예외 종류만 남긴다. 지우는 값은 남기지 않는다(예외 메시지에는 값이 들어갈 수 있어 기록하지 않는다).
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.member.withdrawal-purge", name = "enabled", havingValue = "true")
public class WithdrawnMemberPurge {

    /** 정리한 회원의 닉네임. 화면의 탈퇴 표시와 같은 말이며, 공백이 있어 가입 닉네임 규칙을 통과하지 못한다. */
    static final String PLACEHOLDER_NICKNAME = "탈퇴한 회원";

    private final MemberPurgeMapper mapper;
    private final ProfileImageCleanup profileImages;
    private final DeadlockRetryTransaction tx;
    private final WithdrawalPurgeProperties properties;
    private final Clock clock;

    /**
     * 한 번의 실행 결과.
     *
     * @param purged 이번에 정리한 회원 번호
     * @param failed 실패해 다음 실행으로 넘긴 회원 번호
     */
    public record Result(List<Long> purged, List<Long> failed) {}

    /** 한 시도가 커밋 뒤 지울 객체. */
    private record Purged(String profileImageKey) {}

    /** 처리 시각이 된 회원을 최대 {@code batch-size}명 정리한다. 트랜잭션 밖에서 부른다. */
    @Transactional(propagation = Propagation.NEVER)
    public Result purgeDue() {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        LocalDateTime cutoff = now.minus(properties.retention());
        List<Long> purged = new ArrayList<>();
        List<Long> failed = new ArrayList<>();
        // 트랜잭션 밖에서 조회하면 커넥션이 이 메서드가 끝날 때까지 반환되지 않는다(mybatis.md 9.1).
        List<Long> due =
                tx.execute("withdrawn-member-purge-select", () -> mapper.selectDueIds(cutoff, properties.batchSize()));
        for (long memberId : due) {
            try {
                Optional<Purged> done = tx.execute("withdrawn-member-purge", () -> purgeOnce(memberId, cutoff, now));
                if (done.isPresent()) {
                    purged.add(memberId);
                    profileImages.deleteNow(done.get().profileImageKey());
                }
            } catch (RuntimeException e) {
                failed.add(memberId);
                log.warn(
                        "withdrawn member purge failed; will retry next run. memberId={} cause={}",
                        memberId,
                        e.getClass().getSimpleName());
            }
        }
        return new Result(List.copyOf(purged), List.copyOf(failed));
    }

    /** DB 쓰기만 한다(교착이면 처음부터 다시 실행된다). 대상이 아니게 됐으면 빈 값. */
    private Optional<Purged> purgeOnce(long memberId, LocalDateTime cutoff, LocalDateTime now) {
        Optional<Target> target = mapper.lockDue(memberId, cutoff);
        if (target.isEmpty()) {
            return Optional.empty();
        }
        // 탈퇴가 이미 키를 비우고 기록했으므로 보통 null이다. 남아 있으면 같은 대기열에 넣는다.
        String recordedKey = profileImages.record(memberId, target.get().profileImageKey());
        mapper.deleteSocialAccounts(memberId);
        mapper.deleteProviderRevocations(memberId);
        mapper.deleteReceivedNotifications(memberId);
        mapper.deleteWatchItems(memberId);
        mapper.deleteWatchGroups(memberId);
        mapper.unlinkDailyViews(memberId);
        mapper.clearAiContent(memberId);
        mapper.clearCardDisplay(memberId, now);
        mapper.anonymizeMember(memberId, PLACEHOLDER_NICKNAME, now);
        return Optional.of(new Purged(recordedKey));
    }
}
