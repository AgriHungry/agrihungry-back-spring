package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * SCRUM-37 인수 검토(M-10~M-13)의 Docker 없는 서비스 단위 검증. Testcontainers 통합 테스트({@code FollowApiIntegrationTest})는 로컬에서
 * Docker가 없으면 건너뛰므로, 서비스가 DB 결과와 무관하게 스스로 정하는 판정만 여기서 고정한다.
 *
 * <ul>
 *   <li>자기 팔로우·자기 해제는 DB를 건드리기 전에 거부한다
 *   <li>두 회원 행 잠금은 요청 방향과 무관하게 ID 오름차순이다(맞팔로우 교착 방지 전제)
 *   <li>오류 우선순위: 요청자 비활성 401 → 대상 없음/비활성 404 → 중복 409·관계 없음 404. 실패 시 관계·알림을 쓰지 않는다
 *   <li>게스트는 저장소 행이 {@code viewerFollows=true}여도 {@code isFollowing}·{@code isMe}가 false다
 *   <li>잘못된 커서는 대상 회원 조회 전에 400이고, 발급한 {@code nextCursor}는 마이크로초까지 같은 위치로 되돌아온다
 * </ul>
 *
 * 실제 SQL·잠금·인덱스는 검증하지 않는다(통합 테스트 소관). 목록 방식(D14)은 이 단위 테스트의 대상이 아니다.
 */
class FollowServiceAcceptanceTest {

    private static final long LOW = 3;
    private static final long HIGH = 9;
    private static final Instant NOW = Instant.parse("2026-12-02T03:04:05.123456789Z");

    private final FollowMapper repo = mock(FollowMapper.class);
    private final FollowReader reader = mock(FollowReader.class);
    private final NotificationWriter notifications = mock(NotificationWriter.class);
    private final PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    private final FollowService service = new FollowService(
            repo, reader, notifications, Clock.fixed(NOW, JpaAuditingConfig.KST), new DeadlockRetryTransaction(tm));

    FollowServiceAcceptanceTest() {
        when(tm.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus(true));
    }

    // ---------------------------------------------------------------- M-12·M-13 자기 자신

    @Test
    @DisplayName("자기 팔로우는 400 CANNOT_FOLLOW_SELF이며 회원 잠금·INSERT·알림을 하지 않는다")
    void follow_self_rejectedBeforeAnyDatabaseAccess() {
        assertCode(() -> service.follow(LOW, LOW), ErrorCode.CANNOT_FOLLOW_SELF);
        verifyNoInteractions(repo, reader, notifications);
    }

    @Test
    @DisplayName("자기 해제는 404 NOT_FOLLOWING(구현 선택, follow.md §7.5)이며 DB를 건드리지 않는다")
    void unfollow_self_rejectedBeforeAnyDatabaseAccess() {
        assertCode(() -> service.unfollow(LOW, LOW), ErrorCode.NOT_FOLLOWING);
        verifyNoInteractions(repo, reader, notifications);
    }

    // ---------------------------------------------------------------- 잠금 순서

    @Test
    @DisplayName("팔로우·해제 모두 요청 방향과 무관하게 회원 행을 ID 오름차순으로 잠근다")
    void writes_lockMembersInAscendingIdOrder() {
        active(LOW, HIGH);
        when(repo.insert(anyLong(), anyLong(), any())).thenReturn(1L);
        when(repo.delete(anyLong(), anyLong())).thenReturn(1);

        service.follow(HIGH, LOW); // 큰 ID가 작은 ID를 팔로우
        service.follow(LOW, HIGH);
        service.unfollow(HIGH, LOW);
        service.unfollow(LOW, HIGH);

        InOrder order = inOrder(repo);
        for (int i = 0; i < 4; i++) {
            order.verify(repo).lockMemberStatus(LOW);
            order.verify(repo).lockMemberStatus(HIGH);
        }
    }

    // ---------------------------------------------------------------- 상태·오류 우선순위

    @Test
    @DisplayName("요청자가 잠금 시점에 비활성이면 대상이 없어도 401 AUTH_UNAUTHORIZED가 먼저이고 쓰지 않는다")
    void follow_inactiveViewer_unauthorizedTakesPrecedence() {
        when(repo.lockMemberStatus(LOW)).thenReturn(Optional.of("WITHDRAWN"));
        when(repo.lockMemberStatus(HIGH)).thenReturn(Optional.empty());

        assertCode(() -> service.follow(LOW, HIGH), ErrorCode.AUTH_UNAUTHORIZED);
        assertCode(() -> service.unfollow(LOW, HIGH), ErrorCode.AUTH_UNAUTHORIZED);
        verify(repo, never()).insert(anyLong(), anyLong(), any());
        verify(repo, never()).delete(anyLong(), anyLong());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("대상이 없거나 탈퇴·정지 상태면 팔로우·해제 모두 404 MEMBER_NOT_FOUND이고 쓰지 않는다")
    void writes_missingOrInactiveTarget_notFound() {
        for (Optional<String> target : List.of(Optional.<String>empty(), Optional.of("WITHDRAWN"), Optional.of("X"))) {
            when(repo.lockMemberStatus(LOW)).thenReturn(Optional.of("ACTIVE"));
            when(repo.lockMemberStatus(HIGH)).thenReturn(target);

            assertCode(() -> service.follow(LOW, HIGH), ErrorCode.MEMBER_NOT_FOUND);
            assertCode(() -> service.unfollow(LOW, HIGH), ErrorCode.MEMBER_NOT_FOUND);
        }
        verify(repo, never()).insert(anyLong(), anyLong(), any());
        verify(repo, never()).delete(anyLong(), anyLong());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("중복 키는 409 ALREADY_FOLLOWING이고 FOLLOW 알림을 쓰지 않는다")
    void follow_duplicate_conflictWithoutNotification() {
        active(LOW, HIGH);
        when(repo.insert(anyLong(), anyLong(), any())).thenThrow(new DuplicateKeyException("uk"));

        assertCode(() -> service.follow(LOW, HIGH), ErrorCode.ALREADY_FOLLOWING);
        verifyNoInteractions(notifications);
        verify(repo, never()).countActiveFollowers(anyLong());
    }

    @Test
    @DisplayName("성공: 관계 시각은 KST 마이크로초로 잘리고 같은 시각·관계 ID로 FOLLOW 알림을 쓴 뒤 유효 팔로워 수를 돌려준다")
    void follow_success_notifiesWithSameRelationAndTimestamp() {
        active(LOW, HIGH);
        LocalDateTime expected = LocalDateTime.of(2026, 12, 2, 12, 4, 5, 123_456_000); // UTC 03:04 → KST 12:04
        when(repo.insert(LOW, HIGH, expected)).thenReturn(77L);
        when(repo.countActiveFollowers(HIGH)).thenReturn(5L);

        FollowResult result = service.follow(LOW, HIGH);

        assertThat(result).isEqualTo(new FollowResult(HIGH, true, 5));
        InOrder order = inOrder(repo, notifications);
        order.verify(repo).insert(LOW, HIGH, expected);
        order.verify(notifications).followed(LOW, HIGH, 77L, expected);
        order.verify(repo).countActiveFollowers(HIGH);
    }

    @Test
    @DisplayName("해제할 관계가 없으면(삭제 0건) 404 NOT_FOLLOWING")
    void unfollow_noRelation_notFollowing() {
        active(LOW, HIGH);
        when(repo.delete(LOW, HIGH)).thenReturn(0);

        assertCode(() -> service.unfollow(LOW, HIGH), ErrorCode.NOT_FOLLOWING);
    }

    // ---------------------------------------------------------------- M-10·M-11 조회자 플래그

    @Test
    @DisplayName("게스트는 저장소가 viewerFollows=true를 돌려줘도 isFollowing·isMe가 false다(§0 응답 기본값)")
    void list_guestFlagsAlwaysFalse() {
        when(repo.isActive(LOW)).thenReturn(true);
        when(reader.page(eq(Direction.FOLLOWERS), eq(LOW), eq(null), eq(null), eq(null), eq(21)))
                .thenReturn(List.of(row(5, at(0), HIGH, true)));

        CursorResponse<MemberListItem> page = service.followers(LOW, null, new CursorParams(null, null));

        assertThat(page.content()).singleElement().satisfies(item -> {
            assertThat(item.following()).isFalse();
            assertThat(item.me()).isFalse();
        });
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    @DisplayName("회원 조회자: isFollowing은 저장소 값, isMe는 항목 회원이 조회자 본인일 때만 true다")
    void list_memberFlags() {
        when(repo.isActive(LOW)).thenReturn(true);
        when(reader.page(eq(Direction.FOLLOWINGS), eq(LOW), eq(HIGH), any(), any(), anyInt()))
                .thenReturn(List.of(row(6, at(2), HIGH, false), row(5, at(1), 4, true), row(4, at(0), 5, false)));

        List<MemberListItem> items =
                service.followings(LOW, HIGH, new CursorParams(null, 20)).content();

        assertThat(items).extracting(MemberListItem::memberId).containsExactly(HIGH, 4L, 5L);
        assertThat(items).extracting(MemberListItem::me).containsExactly(true, false, false);
        assertThat(items).extracting(MemberListItem::following).containsExactly(false, true, false);
    }

    // ---------------------------------------------------------------- 커서

    @Test
    @DisplayName("잘못된 커서·다른 목록·다른 대상 커서는 대상 회원 조회 전에 400 INVALID_CURSOR다")
    void list_invalidCursor_rejectedBeforeDatabase() {
        Instant at = at(0).atZone(JpaAuditingConfig.KST).toInstant();
        for (String cursor : List.of(
                "not-a-cursor",
                CursorCodec.encode("followings", Long.toString(LOW), new Cursor(at, 1)),
                CursorCodec.encode("followers", Long.toString(HIGH), new Cursor(at, 1)),
                CursorCodec.encode("followers", Long.toString(LOW), new Cursor(at.plusNanos(500), 1)))) {
            assertCode(() -> service.followers(LOW, null, new CursorParams(cursor, 20)), ErrorCode.INVALID_CURSOR);
        }
        verifyNoInteractions(repo, reader);
    }

    @Test
    @DisplayName("없는·비활성 대상의 목록은 404 MEMBER_NOT_FOUND이고 페이지 조회를 하지 않는다")
    void list_inactiveTarget_notFoundWithoutPageQuery() {
        when(repo.isActive(LOW)).thenReturn(false);

        assertCode(() -> service.followings(LOW, null, new CursorParams(null, 20)), ErrorCode.MEMBER_NOT_FOUND);
        verify(reader, never()).page(any(), anyLong(), any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("nextCursor는 마지막 항목의 (관계 시각, 관계 ID)를 마이크로초까지 담고, 되돌려 보내면 같은 위치에서 이어 읽는다")
    void list_nextCursorRoundTripsExactPosition() {
        LocalDateTime last = LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_999_000);
        when(repo.isActive(LOW)).thenReturn(true);
        when(reader.page(eq(Direction.FOLLOWERS), eq(LOW), any(), eq(null), eq(null), eq(3)))
                .thenReturn(List.of(
                        row(12, last.plusNanos(1_000), 4, false), row(11, last, 5, false), row(10, last, 6, false)));

        String next = service.followers(LOW, null, new CursorParams(null, 2)).nextCursor();

        assertThat(next).isNotNull();
        Cursor decoded = CursorCodec.decode(next, "followers", Long.toString(LOW));
        assertThat(decoded.id()).isEqualTo(11);
        assertThat(decoded.createdAt())
                .isEqualTo(last.atZone(JpaAuditingConfig.KST).toInstant());

        when(reader.page(eq(Direction.FOLLOWERS), eq(LOW), any(), eq(last), eq(11L), eq(3)))
                .thenReturn(List.of(row(10, last, 6, false)));
        CursorResponse<MemberListItem> second = service.followers(LOW, null, new CursorParams(next, 2));

        assertThat(second.content()).extracting(MemberListItem::memberId).containsExactly(6L);
        assertThat(second.nextCursor()).isNull();
        verify(reader).page(Direction.FOLLOWERS, LOW, null, last, 11L, 3);
    }

    // ---------------------------------------------------------------- 도우미

    private void active(long... ids) {
        for (long id : ids) {
            when(repo.lockMemberStatus(id)).thenReturn(Optional.of("ACTIVE"));
        }
    }

    private static LocalDateTime at(int seconds) {
        return LocalDateTime.of(2026, 11, 30, 10, 0).plusSeconds(seconds);
    }

    private static MemberRow row(long followId, LocalDateTime followedAt, long memberId, boolean viewerFollows) {
        return new MemberRow(followId, followedAt, memberId, "nick" + memberId, null, null, viewerFollows);
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
