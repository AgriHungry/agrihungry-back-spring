package com.agrihungry.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.support.MutableClock;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.IssuedAccessToken;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.MemberRole;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository.Credential;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;

/** M-5의 실패 경계 분류: 커밋 전(변경 없음) / 커밋 호출 실패(불명) / 커밋 뒤(변경 확정, 재로그인). */
class PasswordChangeServiceTest {

    private static final AuthenticatedMember MEMBER =
            new AuthenticatedMember(7L, "0b0e7d1a-6c5f-4a53-9a9e-2f6a1d3c4b5e", 3, MemberRole.USER, Instant.MAX);

    private final MemberPasswordJdbcRepository passwords = mock(MemberPasswordJdbcRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final AuthRateLimiter limiter = mock(AuthRateLimiter.class);
    private final AuthSessionStore sessions = mock(AuthSessionStore.class);
    private final AccessTokenService accessTokens = mock(AccessTokenService.class);
    private final PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    private final TransactionStatus status = mock(TransactionStatus.class);
    private PasswordChangeService service;

    @BeforeEach
    void setUp() {
        AuthProperties properties = mock(AuthProperties.class, Answers.RETURNS_DEEP_STUBS);
        when(properties.refresh().ttl()).thenReturn(Duration.ofDays(14));
        service = new PasswordChangeService(
                passwords,
                encoder,
                limiter,
                sessions,
                accessTokens,
                new RefreshTokenCodec(),
                tm,
                new MutableClock(),
                properties);
        when(passwords.findActive(7L)).thenReturn(Optional.of(new Credential("old-hash", 3)));
        when(encoder.matches("current", "old-hash")).thenReturn(true);
        when(encoder.encode("new-password-1")).thenReturn("new-hash");
        when(tm.getTransaction(any())).thenReturn(status);
        when(passwords.replacePassword(anyLong(), anyInt(), anyString(), any())).thenReturn(1);
        when(accessTokens.issue(7L, MEMBER.sessionId(), 4))
                .thenReturn(new IssuedAccessToken("access", Instant.now(), 1800));
        when(sessions.promote(anyString(), anyLong(), anyInt(), anyInt(), anyString(), any(), any()))
                .thenReturn(true);
    }

    @Test
    @DisplayName("커밋을 확인한 뒤 현재 세션을 토큰 버전+1로 승격하고 새 자격 증명을 돌려준다")
    void success() {
        assertThat(change()).isPresent();
        verify(tm).commit(status);
    }

    @Test
    @DisplayName("조회·트랜잭션 시작 실패는 변경 없음 503이며 커밋과 승격이 없다")
    void failureBeforeUpdate() {
        when(tm.getTransaction(any())).thenThrow(new CannotCreateTransactionException("down"));
        assertCode(this::change, ErrorCode.AUTH_STATE_UNAVAILABLE);

        when(passwords.findActive(7L)).thenThrow(new DataAccessResourceFailureException("down"));
        assertCode(this::change, ErrorCode.AUTH_STATE_UNAVAILABLE);

        verify(tm, never()).commit(any());
        verifyNoInteractions(sessions);
    }

    @Test
    @DisplayName("UPDATE 실패는 롤백 실패가 겹쳐도 커밋을 보내지 않은 503이다")
    void updateFailure() {
        when(passwords.replacePassword(anyLong(), anyInt(), anyString(), any()))
                .thenThrow(new DataAccessResourceFailureException("down"));
        doThrow(new TransactionSystemException("down")).when(tm).rollback(status);

        assertCode(this::change, ErrorCode.AUTH_STATE_UNAVAILABLE);

        verify(tm, never()).commit(any());
        verifyNoInteractions(sessions);
    }

    @Test
    @DisplayName("갱신 행이 없으면 롤백하고 401이다")
    void staleVersion() {
        when(passwords.replacePassword(anyLong(), anyInt(), anyString(), any())).thenReturn(0);

        assertCode(this::change, ErrorCode.AUTH_UNAUTHORIZED);

        verify(tm).rollback(status);
        verify(tm, never()).commit(any());
        verifyNoInteractions(sessions);
    }

    @Test
    @DisplayName("커밋 호출 실패는 결과 불명 503이고 다시 실행하지 않으며 세션을 건드리지 않는다")
    void commitOutcomeUnknown() {
        doThrow(new TransactionSystemException("connection lost")).when(tm).commit(status);

        assertCode(this::change, ErrorCode.PASSWORD_CHANGE_OUTCOME_UNKNOWN);

        verify(passwords, times(1)).replacePassword(anyLong(), anyInt(), anyString(), any());
        verify(tm, times(1)).commit(status);
        verifyNoInteractions(sessions, accessTokens);
    }

    @Test
    @DisplayName("커밋 뒤의 승격 거부·저장소 오류·서명 실패는 모두 ‘변경됨, 재로그인’이다")
    void failureAfterCommit() {
        when(sessions.promote(anyString(), anyLong(), anyInt(), anyInt(), anyString(), any(), any()))
                .thenReturn(false)
                .thenThrow(new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE));
        assertThat(change()).isEmpty();
        assertThat(change()).isEmpty();

        when(accessTokens.issue(7L, MEMBER.sessionId(), 4)).thenThrow(new IllegalStateException("sign"));
        assertThat(change()).isEmpty();
    }

    private Optional<AuthService.TokenIssue> change() {
        return service.change(MEMBER, "current", "new-password-1", "127.0.0.1");
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
