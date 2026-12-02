package com.agrihungry.post.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.post.dto.LikeResult;
import com.agrihungry.post.repository.PostLikeJdbcRepository;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Docker 없이 P-7·P-8 재시도 배선을 확인한다. 재시도마다 잠금 순서(회원 → 게시글)부터 다시 실행하고, 교착 뒤 중복이면 409·없음이면 404처럼 재시도 시점의 상태로 응답이
 * 정해지는지 본다. 실제 InnoDB 롤백은 {@code PostLikeDeadlockRetryIntegrationTest}(Testcontainers)가 확인한다.
 */
class PostLikeServiceDeadlockRetryTest {

    private static final long MEMBER = 7;
    private static final long POST = 11;

    private final PostLikeJdbcRepository repo = mock(PostLikeJdbcRepository.class);
    private final PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    private final PostLikeService service = new PostLikeService(
            repo, Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC), new DeadlockRetryTransaction(tm));

    PostLikeServiceDeadlockRetryTest() {
        when(tm.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus(true));
        when(repo.lockMemberStatus(MEMBER)).thenReturn("ACTIVE");
        when(repo.lockLivePost(POST)).thenReturn(true);
    }

    private static PessimisticLockingFailureException deadlock() {
        return new PessimisticLockingFailureException("deadlock", new SQLException("Deadlock found", "40001", 1213));
    }

    @Test
    @DisplayName("좋아요 INSERT가 교착 희생이면 새 트랜잭션에서 잠금부터 다시 하고 201 결과를 돌려준다")
    void like_deadlockThenSuccess_relocksAndReturnsCreated() {
        doThrow(deadlock()).doNothing().when(repo).insert(anyLong(), anyLong(), any());
        when(repo.count(POST)).thenReturn(1L);

        LikeResult result = service.like(MEMBER, POST);

        assertThat(result).isEqualTo(new LikeResult(POST, true, 1));
        InOrder order = inOrder(repo, tm);
        for (int attempt = 0; attempt < 2; attempt++) {
            order.verify(tm).getTransaction(any());
            order.verify(repo).lockMemberStatus(MEMBER);
            order.verify(repo).lockLivePost(POST);
            order.verify(repo).insert(anyLong(), anyLong(), any());
            if (attempt == 0) {
                order.verify(tm).rollback(any());
            }
        }
        order.verify(repo).count(POST);
        order.verify(tm).commit(any());
    }

    @Test
    @DisplayName("교착 뒤 재시도에서 다른 요청이 이미 좋아요했으면 201이 아니라 409다")
    void like_deadlockThenDuplicate_reportsAlreadyLiked() {
        doThrow(deadlock()).doThrow(new DuplicateKeyException("dup")).when(repo).insert(anyLong(), anyLong(), any());

        assertThatThrownBy(() -> service.like(MEMBER, POST))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ALREADY_LIKED);
        verify(repo, times(2)).insert(anyLong(), anyLong(), any());
        verify(tm, times(2)).rollback(any());
        verify(tm, times(0)).commit(any());
    }

    @Test
    @DisplayName("교착 뒤 재시도에서 좋아요가 이미 없으면 204가 아니라 404다")
    void unlike_deadlockThenMissing_reportsLikeNotFound() {
        when(repo.delete(POST, MEMBER)).thenThrow(deadlock()).thenReturn(0);

        assertThatThrownBy(() -> service.unlike(MEMBER, POST))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.LIKE_NOT_FOUND);
        verify(repo, times(2)).delete(POST, MEMBER);
        verify(repo, times(2)).lockMemberStatus(MEMBER);
    }

    @Test
    @DisplayName("취소가 계속 교착이면 3회 뒤 교착 예외를 던지고 커밋하지 않는다(204를 주장하지 않음)")
    void unlike_deadlockEveryTime_exhausts() {
        when(repo.delete(POST, MEMBER)).thenThrow(deadlock());

        assertThatThrownBy(() -> service.unlike(MEMBER, POST)).isInstanceOf(PessimisticLockingFailureException.class);
        verify(repo, times(3)).delete(POST, MEMBER);
        verify(tm, times(3)).rollback(any());
        verify(tm, times(0)).commit(any());
    }

    @Test
    @DisplayName("409·404·401은 재시도하지 않는다")
    void businessOutcomes_notRetried() {
        doThrow(new DuplicateKeyException("dup")).when(repo).insert(anyLong(), anyLong(), any());
        assertThatThrownBy(() -> service.like(MEMBER, POST)).isInstanceOf(BusinessException.class);
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());

        when(repo.lockLivePost(POST)).thenReturn(false);
        assertThatThrownBy(() -> service.unlike(MEMBER, POST))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.POST_NOT_FOUND);
        verify(repo, times(0)).delete(anyLong(), anyLong());

        when(repo.lockMemberStatus(MEMBER)).thenReturn("WITHDRAWN");
        doNothing().when(repo).insert(anyLong(), anyLong(), any());
        assertThatThrownBy(() -> service.like(MEMBER, POST))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.AUTH_UNAUTHORIZED);
        verify(repo, times(1)).insert(anyLong(), anyLong(), any());
    }
}
