package com.agrihungry.post.view;

import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.post.mapper.PostViewMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P-2 상세 조회 시 일별 조회 기록(W19 SCRUM-63 기준선). 조회수는 누적 컬럼 {@code post.view_count}이며 목록 정렬({@code viewCount,desc})·상세·프로필이 같은
 * 값을 읽는다. 조회 기록이 새로 들어간 트랜잭션에서만 1 올린다.
 *
 * <ul>
 *   <li>회원: 같은 게시글·같은 KST 날짜에 한 행({@code uk_post_daily_view_member}).
 *   <li>비회원: {@link GuestViewCookie} 식별자의 해시로 같은 게시글·같은 KST 날짜에 한 행({@code uk_post_daily_view_guest}).
 *   <li>KST 날짜는 앱 {@link Clock}으로 계산한다(DB 시간대·DEFAULT 비의존).
 *   <li>없거나 삭제된 게시글은 기록하지 않는다(상세가 404).
 * </ul>
 *
 * 미결(D10 등)이라 정하지 않은 것: 작성자 본인 조회 제외 여부(현재는 다른 조회와 같이 센다), 같은 날 비회원으로 본 뒤 로그인했을 때의 중복 제거(현재는 회원 행과 비회원 행이
 * 각각 생길 수 있다), 쿠키 자정 만료, 기록 보관 기간. 이 결정들은 이 클래스만 바꾸면 되도록 기록 진입점을 여기 둔다.
 *
 * <p>기록과 증가를 한 트랜잭션에서 커밋한 뒤 상세를 읽으므로 응답의 {@code viewCount}에 이번 조회가 포함된다. 잠금 충돌(교착·잠금 대기 초과)로 실패하면 조회
 * 기록만 건너뛰고 상세 응답은 실패시키지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PostViewService {

    private final PostViewMapper views;
    private final Clock clock;
    private final TransactionTemplate tx;

    public void recordMemberView(long postId, long memberId) {
        record(postId, memberId, null);
    }

    /** @param guestId {@link GuestViewCookie#read}·{@link GuestViewCookie#newId}가 돌려준 정규화된 식별자 */
    public void recordGuestView(long postId, String guestId) {
        record(postId, null, GuestViewCookie.hash(guestId));
    }

    private void record(long postId, Long memberId, byte[] guestHash) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(ClockConfig.KST)).truncatedTo(ChronoUnit.MICROS);
        LocalDate viewDate = now.toLocalDate();
        try {
            tx.executeWithoutResult(status -> views.recordOncePerDay(postId, viewDate, memberId, guestHash, now));
        } catch (PessimisticLockingFailureException e) {
            log.warn(
                    "post view was not recorded: postId={}, reason={}",
                    postId,
                    e.getClass().getSimpleName());
        }
    }
}
