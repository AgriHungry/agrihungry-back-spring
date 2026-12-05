package com.agrihungry.member.service;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.Cursor;
import com.agrihungry.global.response.CursorCodec;
import com.agrihungry.global.response.CursorParams;
import com.agrihungry.global.response.CursorResponse;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.dto.FollowResponses.FollowResult;
import com.agrihungry.member.dto.FollowResponses.MemberListItem;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.FollowMapper.Direction;
import com.agrihungry.member.repository.FollowReader;
import com.agrihungry.member.repository.FollowReader.MemberRow;
import com.agrihungry.notification.service.NotificationWriter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 팔로우 관계(M-10~M-13).
 *
 * <h2>쓰기 직렬화(API v2 탈퇴 처리 · M-6 경계)</h2>
 *
 * 팔로우·해제는 한 트랜잭션 안에서 (1) 요청 회원과 대상 회원 행을 <b>ID 오름차순</b>으로 {@code SELECT … FOR SHARE}해 활성 상태를 확인하고 (2) 관계를
 * 쓴다. 공유 잠금은 커밋까지 유지되므로, 회원 행을 배타 잠금하는 탈퇴 트랜잭션과는 반드시 한쪽이 먼저 끝난다.
 *
 * <ul>
 *   <li>팔로우가 먼저 커밋하면 탈퇴는 그 뒤에 잠금을 얻고 새 관계까지 지운다.
 *   <li>탈퇴가 먼저 커밋하면 팔로우는 잠금을 얻은 뒤 {@code WITHDRAWN}을 읽고 쓰지 않는다(요청자 401, 대상 404).
 * </ul>
 *
 * <h2>교착 재시도</h2>
 *
 * 회원 행 잠금은 공유 잠금이라 같은 두 회원의 쓰기끼리는 직렬화하지 않는다. 같은 관계의 M-13 DELETE가 관계 행을 X 잠그는 동안 M-12 INSERT 여러 건이 중복
 * 키 S 잠금을 기다리다가, DELETE 커밋 뒤 함께 삽입 의도 잠금을 요청하면 InnoDB 교착(1213)이 난다. CI 실행 46792159547에서 이 경합 중 {@code INSERT INTO
 * follow} 교착 3건이 500이 된 것을 관찰했고, 위 경로는 그 관찰에 대한 해석이다(P-7·P-8과 같은 구조). 그래서 팔로우·해제는 {@link DeadlockRetryTransaction}으로
 * 실행한다.
 *
 * <ul>
 *   <li>교착 희생 시도는 InnoDB가 관계와 FOLLOW 알림을 함께 롤백하고, 재시도는 <b>새 트랜잭션</b>에서 회원 잠금(ID 오름차순)부터 다시 해 커밋된 현재 상태로
 *       201/409·204/404를 정한다. 롤백된 시도의 결과나 알림은 남지 않는다.
 *   <li>재시도 대상은 1213뿐이다. 잠금 대기 초과·비즈니스 예외·커밋 실패는 재시도하지 않으며, 최대 횟수를 넘기면 500이고 커밋된 쓰기는 없다.
 *   <li>바깥 트랜잭션 안에서 호출되면 재시도하지 않고 한 번만 실행한다(현재 호출자는 컨트롤러뿐이다).
 *   <li>회원 행을 {@code FOR UPDATE}로 바꿔 직렬화하지 않는다. 인기 회원을 팔로우하는 모든 요청이 한 줄로 서고, 다른 {@code FOR SHARE} 경로와 새 대기 순환을 만들 수
 *       있어서다.
 * </ul>
 *
 * 탈퇴 서비스({@link MemberWithdrawalService})가 지키는 규칙은 {@code docs/db/follow.md} §7.4에 적었다: 관계를 지우기 <b>전에</b> 자기 회원 행을 {@code FOR UPDATE}(또는
 * 상태 {@code UPDATE})로 잠가야 하고, 다른 회원 행은 잠그지 않는다.
 *
 * <h2>목록</h2>
 *
 * 팔로워(M-11)·팔로잉(M-10) 모두 관계 생성 순서 {@code createdAt DESC, id DESC}의 커서 방식이다(15 D14, 2026-12-02 결정완료·변경 가능).
 */
@Service
@RequiredArgsConstructor
public class FollowService {

    static final String FOLLOWERS = "followers";
    static final String FOLLOWINGS = "followings";

    /** MySQL {@code DATETIME} 범위. 이 밖의 커서는 위조로 보고 거부한다. */
    private static final LocalDateTime MIN_DATETIME = LocalDateTime.of(1000, 1, 1, 0, 0);

    private static final LocalDateTime MAX_DATETIME = LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000);

    private static final String ACTIVE = "ACTIVE";

    private final FollowMapper follows;
    private final FollowReader reader;
    private final NotificationWriter notifications;
    private final Clock clock;
    private final DeadlockRetryTransaction tx;

    // ---------------------------------------------------------------- 목록(M-10·M-11)

    @Transactional(readOnly = true)
    public CursorResponse<MemberListItem> followers(long memberId, Long viewerId, CursorParams params) {
        return list(Direction.FOLLOWERS, FOLLOWERS, memberId, viewerId, params);
    }

    @Transactional(readOnly = true)
    public CursorResponse<MemberListItem> followings(long memberId, Long viewerId, CursorParams params) {
        return list(Direction.FOLLOWINGS, FOLLOWINGS, memberId, viewerId, params);
    }

    private CursorResponse<MemberListItem> list(
            Direction direction, String listType, long memberId, Long viewerId, CursorParams params) {
        String scope = Long.toString(memberId);
        // 커서 형식·목록 종류·대상 검사는 DB를 쓰지 않으므로 먼저 한다.
        Cursor cursor = CursorCodec.decode(params.cursor(), listType, scope);
        LocalDateTime afterCreatedAt = cursor == null ? null : toKst(cursor);
        if (!follows.isActive(memberId)) {
            throw new BusinessException(ErrorCode.MEMBER_NOT_FOUND);
        }
        int size = params.size();
        List<MemberRow> fetched = reader.page(
                direction, memberId, viewerId, afterCreatedAt, cursor == null ? null : cursor.id(), size + 1);
        return CursorResponse.of(fetched, size, listType, scope, FollowService::cursorOf)
                .map(row -> new MemberListItem(
                        row.memberId(),
                        row.nickname(),
                        row.bio(),
                        row.profileImageUrl(),
                        viewerId != null && row.viewerFollows(),
                        viewerId != null && viewerId == row.memberId()));
    }

    // ---------------------------------------------------------------- 쓰기(M-12·M-13)

    public FollowResult follow(long viewerId, long targetId) {
        if (viewerId == targetId) {
            throw new BusinessException(ErrorCode.CANNOT_FOLLOW_SELF);
        }
        return tx.execute("follow", () -> followOnce(viewerId, targetId));
    }

    public void unfollow(long viewerId, long targetId) {
        if (viewerId == targetId) {
            // 자기 관계는 CHECK 제약상 존재할 수 없다.
            throw new BusinessException(ErrorCode.NOT_FOLLOWING);
        }
        tx.run("unfollow", () -> unfollowOnce(viewerId, targetId));
    }

    /** 한 시도. {@link DeadlockRetryTransaction}이 연 트랜잭션 안에서 실행된다. */
    private FollowResult followOnce(long viewerId, long targetId) {
        lockActive(viewerId, targetId);
        LocalDateTime now = now();
        long followId;
        try {
            followId = follows.insert(viewerId, targetId, now);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.ALREADY_FOLLOWING);
        }
        // 같은 트랜잭션: 관계가 롤백되면 FOLLOW 알림도 남지 않는다(W35).
        notifications.followed(viewerId, targetId, followId, now);
        return new FollowResult(targetId, true, follows.countActiveFollowers(targetId));
    }

    /** 한 시도. {@link DeadlockRetryTransaction}이 연 트랜잭션 안에서 실행된다. */
    private void unfollowOnce(long viewerId, long targetId) {
        lockActive(viewerId, targetId);
        if (follows.delete(viewerId, targetId) == 0) {
            throw new BusinessException(ErrorCode.NOT_FOLLOWING);
        }
    }

    /**
     * 두 회원 행을 ID 오름차순으로 공유 잠금하고 활성 상태를 확인한다. 순서를 고정해 같은 두 회원을 서로 반대로 팔로우하는 동시 요청끼리, 그리고 탈퇴와의 잠금 순환을 막는다.
     * 요청 회원이 비활성이면 세션이 더 이상 유효하지 않은 것으로 보고 401(게시글 쓰기와 같은 규칙), 대상이 없거나 비활성이면 404다.
     */
    private void lockActive(long viewerId, long targetId) {
        long first = Math.min(viewerId, targetId);
        long second = Math.max(viewerId, targetId);
        boolean firstActive = isActive(follows.lockMemberStatus(first).orElse(null));
        boolean secondActive = isActive(follows.lockMemberStatus(second).orElse(null));
        boolean viewerActive = viewerId == first ? firstActive : secondActive;
        boolean targetActive = targetId == first ? firstActive : secondActive;
        if (!viewerActive) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        if (!targetActive) {
            throw new BusinessException(ErrorCode.MEMBER_NOT_FOUND);
        }
    }

    private static boolean isActive(String status) {
        return ACTIVE.equals(status);
    }

    // ---------------------------------------------------------------- 커서·시각

    private static Cursor cursorOf(MemberRow row) {
        return new Cursor(row.followedAt().atZone(JpaAuditingConfig.KST).toInstant(), row.followId());
    }

    /** 커서의 시각을 저장 형식(KST DATETIME(6))으로 되돌린다. 마이크로초 단위가 아니거나 DATETIME 범위 밖이면 위조된 커서다. */
    private static LocalDateTime toKst(Cursor cursor) {
        if (cursor.createdAt().getNano() % 1_000 != 0) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        LocalDateTime at;
        try {
            at = LocalDateTime.ofInstant(cursor.createdAt(), JpaAuditingConfig.KST);
        } catch (java.time.DateTimeException e) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        if (at.isBefore(MIN_DATETIME) || at.isAfter(MAX_DATETIME)) {
            throw new BusinessException(ErrorCode.INVALID_CURSOR);
        }
        return at;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
