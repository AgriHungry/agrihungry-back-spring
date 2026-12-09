package com.agrihungry.challenge.service;

import com.agrihungry.challenge.config.ChallengeImageUrls;
import com.agrihungry.challenge.domain.ChallengeStatus;
import com.agrihungry.challenge.domain.MyStatus;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeDetail;
import com.agrihungry.challenge.dto.ChallengeResponses.ChallengeSummary;
import com.agrihungry.challenge.dto.ChallengeResponses.My;
import com.agrihungry.challenge.mapper.ChallengeMapper;
import com.agrihungry.challenge.mapper.ChallengeMapper.ChallengeRow;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.post.domain.Viewer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 챌린지 조회(CH-2·CH-3·CH-7). 목록은 건수와 한 페이지 조회 2회의 고정된 쿼리만 쓴다: 참여자 수와 내 참여(인증 수·오늘 인증 여부)는 같은 문장에서 계산한다(행마다 조회하지 않는다). 상태는
 * 저장하지 않고 KST 오늘 날짜로 계산한다. 삭제된 챌린지는 CH-2·CH-3에서 없는 것과 같고, CH-7에는 {@code deleted=true}·{@code status=ENDED}로 남는다.
 */
@Service
@RequiredArgsConstructor
public class ChallengeQueryService {

    private final ChallengeMapper challenges;
    private final ChallengeImageUrls imageUrls;
    private final Clock clock;

    /** @param status {@code null}이면 전체. 값 검증은 호출자가 한다 */
    @Transactional(readOnly = true)
    public PageResponse<ChallengeSummary> list(ChallengeStatus status, PageParams page, Viewer viewer) {
        LocalDate today = LocalDate.now(clock);
        String statusName = status == null ? null : status.name();
        long total = challenges.countPage(today, statusName);
        List<ChallengeRow> rows = total == 0
                ? List.of()
                : challenges.selectPage(viewerId(viewer), today, statusName, offset(page), page.size());
        return page(rows, total, page, today);
    }

    /** CH-3. 없거나 삭제된 챌린지는 404 {@code CHALLENGE_NOT_FOUND}. */
    @Transactional(readOnly = true)
    public ChallengeDetail detail(long challengeId, Viewer viewer) {
        LocalDate today = LocalDate.now(clock);
        ChallengeRow row = challenges
                .selectOne(challengeId, viewerId(viewer), today)
                .filter(found -> found.deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHALLENGE_NOT_FOUND));
        return toDetail(row, today, viewer != null && viewer.role() == MemberRole.ADMIN);
    }

    /** CH-7. */
    @Transactional(readOnly = true)
    public PageResponse<ChallengeSummary> mine(long memberId, PageParams page) {
        LocalDate today = LocalDate.now(clock);
        long total = challenges.countMy(memberId);
        List<ChallengeRow> rows =
                total == 0 ? List.of() : challenges.selectMyPage(memberId, today, offset(page), page.size());
        return page(rows, total, page, today);
    }

    private PageResponse<ChallengeSummary> page(List<ChallengeRow> rows, long total, PageParams page, LocalDate today) {
        List<ChallengeSummary> content =
                rows.stream().map(row -> toSummary(row, today)).toList();
        return PageResponse.from(new PageImpl<>(content, PageRequest.of(page.page() - 1, page.size()), total));
    }

    private ChallengeSummary toSummary(ChallengeRow row, LocalDate today) {
        ChallengeStatus status = status(row, today);
        return new ChallengeSummary(
                row.id(),
                row.type(),
                row.title(),
                imageUrls.coverUrl(row.id(), row.imageKey()),
                row.startDate().toString(),
                row.endDate().toString(),
                row.goalCount(),
                status.name(),
                row.participantCount(),
                row.deletedAt() != null,
                my(row, status));
    }

    private ChallengeDetail toDetail(ChallengeRow row, LocalDate today, boolean admin) {
        ChallengeStatus status = status(row, today);
        return new ChallengeDetail(
                row.id(),
                row.type(),
                row.title(),
                row.description(),
                imageUrls.coverUrl(row.id(), row.imageKey()),
                row.startDate().toString(),
                row.endDate().toString(),
                row.goalCount(),
                status.name(),
                row.participantCount(),
                row.deletedAt() != null,
                my(row, status),
                admin && row.deletedAt() == null,
                format(row.createdAt()));
    }

    /** 삭제된 챌린지는 날짜와 무관하게 ENDED다. */
    static ChallengeStatus status(ChallengeRow row, LocalDate today) {
        return row.deletedAt() != null
                ? ChallengeStatus.ENDED
                : ChallengeStatus.of(row.startDate(), row.endDate(), today);
    }

    static My my(ChallengeRow row, ChallengeStatus status) {
        if (row.myParticipationId() == null) {
            return null;
        }
        MyStatus myStatus = MyStatus.judge(row.myQuitAt() != null, row.myCheckinCount(), row.goalCount(), status);
        return new My(myStatus.name(), row.myCheckinCount(), row.myCheckedInToday(), format(row.myJoinedAt()));
    }

    static String format(LocalDateTime kst) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                kst.atZone(ClockConfig.KST).toOffsetDateTime());
    }

    private static Long viewerId(Viewer viewer) {
        return viewer == null ? null : viewer.memberId();
    }

    private static long offset(PageParams page) {
        return (long) (page.page() - 1) * page.size();
    }
}
