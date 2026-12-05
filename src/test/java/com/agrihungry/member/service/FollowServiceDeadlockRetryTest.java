package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.dto.FollowResponses.FollowResult;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.repository.FollowReader;
import com.agrihungry.notification.service.NotificationWriter;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Docker 없이 M-12·M-13 교착 재시도 배선을 확인한다(CI 46792159547의 {@code INSERT INTO follow} 교착 500 대응).
 *
 * <ul>
 *   <li>재시도마다 새 트랜잭션에서 회원 잠금(ID 오름차순)부터 다시 하고, 실패한 시도는 롤백된다(관계·FOLLOW 알림 함께)
 *   <li>재시도 시점의 상태로 201/409·204/404가 정해진다
 *   <li>교착이 계속되면 정해진 횟수 뒤 교착 예외(500)이고 커밋하지 않는다
 *   <li>1205 잠금 대기 초과·비즈니스 예외·커밋 실패·바깥 트랜잭션 참여는 재시도하지 않는다
 * </ul>
 *
 * 실제 InnoDB 롤백(관계·알림 행이 남지 않음)은 {@code FollowDeadlockRetryIntegrationTest}(Testcontainers)가 확인한다.
 */
class FollowServiceDeadlockRetryTest {

    private static final long LOW = 3;
    private static final long HIGH = 9;

    private final FollowMapper repo = mock(FollowMapper.class);
    private final FollowReader reader = mock(FollowReader.class);
    private final NotificationWriter notifications = mock(NotificationWriter.class);
    private final PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    private final FollowService service = new FollowService(
            repo,
            reader,
            notifications,
            Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), JpaAuditingConfig.KST),
            new DeadlockRetryTransaction(tm));

    FollowServiceDeadlockRetryTest() {
        when(tm.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus(true));
        when(repo.lockMemberStatus(LOW)).thenReturn(Optional.of("ACTIVE"));
        when(repo.lockMemberStatus(HIGH)).thenReturn(Optional.of("ACTIVE"));
    }

    private static PessimisticLockingFailureException deadlock() {
        return new CannotAcquireLockException(
                "deadlock", new SQLException("Deadlock found when trying to get lock", "40001", 1213));
    }

    // ---------------------------------------------------------------- M-12

    @Test
    @DisplayName("INSERT 교착이면 롤백 뒤 새 트랜잭션에서 잠금부터 다시 하고, 알림은 성공한 시도에서 한 번만 쓴 뒤 201 결과다")
    void follow_deadlockOnInsertThenSuccess_relocksAndNotifiesOnce() {
        when(repo.insert(anyLong(), anyLong(), any())).thenThrow(deadlock()).thenReturn(42L);
        when(repo.countActiveFollowers(LOW)).thenReturn(1L);

        FollowResult result = service.follow(HIGH, LOW);

        assertThat(result).isEqualTo(new FollowResult(LOW, true, 1));
        InOrder order = inOrder(repo, notifications, tm);
        order.verify(tm).getTransaction(any());
        order.verify(repo).lockMemberStatus(LOW);
        order.verify(repo).lockMemberStatus(HIGH);
        order.verify(repo).insert(anyLong(), anyLong(), any());
        order.verify(tm).rollback(any());
        order.verify(tm).getTransaction(any());
        order.verify(repo).lockMemberStatus(LOW);
        order.verify(repo).lockMemberStatus(HIGH);
        order.verify(repo).insert(anyLong(), anyLong(), any());
        order.verify(notifications).followed(eq(HIGH), eq(LOW), eq(42L), any());
        order.verify(repo).countActiveFollowers(LOW);
        order.verify(tm).commit(any());
        verify(notifications, times(1)).followed(anyLong(), anyLong(), anyLong(), any());
        verify(tm, times(1)).rollback(any());
    }

    @Test
    @DisplayName("알림을 쓴 뒤 교착이면 그 시도(관계+알림)를 통째로 롤백하고 재시도에서 새 관계 ID로 알림을 다시 쓴다")
    void follow_deadlockAfterNotification_wholeAttemptRolledBackAndRetried() {
        when(repo.insert(anyLong(), anyLong(), any())).thenReturn(41L).thenReturn(42L);
        when(repo.countActiveFollowers(LOW)).thenThrow(deadlock()).thenReturn(1L);

        FollowResult result = service.follow(HIGH, LOW);

        assertThat(result).isEqualTo(new FollowResult(LOW, true, 1));
        InOrder order = inOrder(notifications, tm);
        order.verify(notifications).followed(eq(HIGH), eq(LOW), eq(41L), any());
        order.verify(tm).rollback(any());
        order.verify(notifications).followed(eq(HIGH), eq(LOW), eq(42L), any());
        order.verify(tm).commit(any());
        verify(tm, times(1)).commit(any());
    }

    @Test
    @DisplayName("교착 뒤 재시도에서 다른 요청이 이미 팔로우했으면 201이 아니라 409이고, 커밋·알림이 없다")
    void follow_deadlockThenDuplicate_conflictWithoutNotification() {
        when(repo.insert(anyLong(), anyLong(), any())).thenThrow(deadlock()).thenThrow(new DuplicateKeyException("uk"));

        assertCode(() -> service.follow(LOW, HIGH), ErrorCode.ALREADY_FOLLOWING);
        verify(repo, times(2)).insert(anyLong(), anyLong(), any());
        verify(tm, times(2)).rollback(any());
        verify(tm, never()).commit(any());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("교착 뒤 재시도에서 대상이 탈퇴했으면 404이고 다시 쓰지 않는다")
    void follow_deadlockThenTargetWithdrawn_notFound() {
        when(repo.insert(anyLong(), anyLong(), any())).thenThrow(deadlock());
        when(repo.lockMemberStatus(HIGH)).thenReturn(Optional.of("ACTIVE")).thenReturn(Optional.of("WITHDRAWN"));

        assertCode(() -> service.follow(LOW, HIGH), ErrorCode.MEMBER_NOT_FOUND);
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());
        verify(tm, never()).commit(any());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("팔로우가 매번 교착이면 3회 뒤 교착 예외(500)이고 커밋하지 않는다(201·알림을 주장하지 않음)")
    void follow_deadlockEveryAttempt_exhaustsWithoutCommit() {
        when(repo.insert(anyLong(), anyLong(), any())).thenReturn(41L, 42L, 43L);
        when(repo.countActiveFollowers(HIGH)).thenThrow(deadlock());

        assertThatThrownBy(() -> service.follow(LOW, HIGH)).isInstanceOf(PessimisticLockingFailureException.class);
        verify(repo, times(3)).insert(anyLong(), anyLong(), any());
        // 시도마다 알림을 썼지만 모두 같은 트랜잭션과 함께 롤백됐다.
        verify(notifications, times(3)).followed(anyLong(), anyLong(), anyLong(), any());
        verify(tm, times(3)).rollback(any());
        verify(tm, never()).commit(any());
    }

    // ---------------------------------------------------------------- M-13

    @Test
    @DisplayName("해제 DELETE 교착 뒤 재시도가 1행을 지우면 204이고, 잠금부터 다시 한다")
    void unfollow_deadlockThenSuccess_relocks() {
        when(repo.delete(LOW, HIGH)).thenThrow(deadlock()).thenReturn(1);

        service.unfollow(LOW, HIGH);

        verify(repo, times(2)).lockMemberStatus(LOW);
        verify(repo, times(2)).lockMemberStatus(HIGH);
        verify(repo, times(2)).delete(LOW, HIGH);
        verify(tm, times(1)).rollback(any());
        verify(tm, times(1)).commit(any());
    }

    @Test
    @DisplayName("교착 뒤 재시도에서 관계가 이미 없으면 204가 아니라 404 NOT_FOLLOWING이다")
    void unfollow_deadlockThenMissing_notFollowing() {
        when(repo.delete(LOW, HIGH)).thenThrow(deadlock()).thenReturn(0);

        assertCode(() -> service.unfollow(LOW, HIGH), ErrorCode.NOT_FOLLOWING);
        verify(repo, times(2)).delete(LOW, HIGH);
        verify(tm, never()).commit(any());
    }

    @Test
    @DisplayName("해제가 매번 교착이면 3회 뒤 교착 예외이고 커밋하지 않는다(204를 주장하지 않음)")
    void unfollow_deadlockEveryAttempt_exhausts() {
        when(repo.delete(LOW, HIGH)).thenThrow(deadlock());

        assertThatThrownBy(() -> service.unfollow(LOW, HIGH)).isInstanceOf(PessimisticLockingFailureException.class);
        verify(repo, times(3)).delete(LOW, HIGH);
        verify(tm, times(3)).rollback(any());
        verify(tm, never()).commit(any());
    }

    // ---------------------------------------------------------------- 재시도하지 않는 경우

    @Test
    @DisplayName("잠금 대기 초과(1205)는 재시도하지 않는다")
    void lockWaitTimeout_notRetried() {
        when(repo.insert(anyLong(), anyLong(), any()))
                .thenThrow(new CannotAcquireLockException(
                        "timeout", new SQLException("Lock wait timeout exceeded", "40001", 1205)));

        assertThatThrownBy(() -> service.follow(LOW, HIGH)).isInstanceOf(CannotAcquireLockException.class);
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("커밋 실패는 결과를 알 수 없으므로 재시도하지 않는다(관계·알림을 다시 쓰지 않음)")
    void commitFailure_notRetried() {
        when(repo.insert(anyLong(), anyLong(), any())).thenReturn(41L);
        doThrow(new TransactionSystemException("commit", new SQLTransientConnectionException("gone")))
                .when(tm)
                .commit(any());

        assertThatThrownBy(() -> service.follow(LOW, HIGH)).isInstanceOf(TransactionSystemException.class);
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());
        verify(notifications, times(1)).followed(anyLong(), anyLong(), anyLong(), any());
        verify(tm, times(1)).getTransaction(any());
    }

    @Test
    @DisplayName("바깥 트랜잭션 안에서 호출되면 교착이어도 재시도하지 않고 한 번만 실행한다")
    void insideOuterTransaction_notRetried() {
        when(repo.insert(anyLong(), anyLong(), any())).thenThrow(deadlock());
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> service.follow(LOW, HIGH)).isInstanceOf(PessimisticLockingFailureException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("자기 팔로우·자기 해제는 트랜잭션을 열지 않는다")
    void self_rejectedBeforeTransaction() {
        assertCode(() -> service.follow(LOW, LOW), ErrorCode.CANNOT_FOLLOW_SELF);
        assertCode(() -> service.unfollow(LOW, LOW), ErrorCode.NOT_FOLLOWING);
        verifyNoInteractions(tm, notifications);
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
