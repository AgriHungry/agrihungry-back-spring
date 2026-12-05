package com.agrihungry.auth.service;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.ratelimit.AuthRateLimiter.LoginReservation;
import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.IssuedAccessToken;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository.Credential;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

/**
 * M-5 비밀번호 변경(docs/db/member-auth.md §3.4). MySQL에 새 해시와 {@code auth_version}+1을 커밋하는 시점에 이전 버전의 모든 자격 증명이 무효가 되고, 그 뒤 현재
 * Redis 세션만 새 버전으로 승격한다. 다른 세션은 버전 불일치로 거부되므로 Redis에서 따로 지우지 않는다(TTL로 만료).
 *
 * <ul>
 *   <li>커밋 호출 전 실패: 변경 없음. 저장소 오류는 503 {@code AUTH_STATE_UNAVAILABLE}.
 *   <li>커밋 호출 실패: 결과 불명 503 {@code PASSWORD_CHANGE_OUTCOME_UNKNOWN}. 다시 실행하지 않고 Redis 세션을 건드리지 않는다.
 *   <li>커밋 성공 뒤 실패: 변경은 확정이다. 빈 결과를 돌려주며 호출자는 ‘재로그인 필요’로 응답한다.
 * </ul>
 *
 * 트랜잭션 경계를 직접 다뤄야 하므로 {@code @Transactional}을 붙이지 않는다. 비밀번호·토큰·해시는 로그에 남기지 않는다.
 */
@Slf4j
@Service
public class PasswordChangeService {

    private final MemberPasswordJdbcRepository passwords;
    private final PasswordEncoder passwordEncoder;
    private final AuthRateLimiter rateLimiter;
    private final AuthSessionStore sessions;
    private final AccessTokenService accessTokens;
    private final RefreshTokenCodec refreshTokens;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;
    private final Duration refreshTtl;

    public PasswordChangeService(
            MemberPasswordJdbcRepository passwords,
            PasswordEncoder passwordEncoder,
            AuthRateLimiter rateLimiter,
            AuthSessionStore sessions,
            AccessTokenService accessTokens,
            RefreshTokenCodec refreshTokens,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AuthProperties properties) {
        this.passwords = passwords;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiter = rateLimiter;
        this.sessions = sessions;
        this.accessTokens = accessTokens;
        this.refreshTokens = refreshTokens;
        this.transactionManager = transactionManager;
        this.clock = clock;
        this.refreshTtl = properties.refresh().ttl();
    }

    /**
     * @param newPassword 호출 전에 {@code @ValidPassword}로 검증한 값
     * @return 승격에 성공하면 새 자격 증명. 비어 있으면 비밀번호는 변경됐지만 다시 로그인해야 한다
     */
    public Optional<TokenIssue> change(
            AuthenticatedMember member, String currentPassword, String newPassword, String clientIp) {
        Credential credential = findCredential(member.memberId())
                .filter(found -> found.authVersion() == member.authVersion())
                .orElseThrow(PasswordChangeService::unauthorized);
        if (credential.passwordHash() == null) {
            throw new BusinessException(ErrorCode.PASSWORD_NOT_SET);
        }
        verifyCurrent(member.memberId(), currentPassword, credential.passwordHash(), clientIp);

        // bcrypt는 행 잠금 밖에서 한다. 그 사이의 변경·탈퇴는 조건부 UPDATE가 걸러낸다.
        commit(member.memberId(), member.authVersion(), passwordEncoder.encode(newPassword));

        return promote(member, member.authVersion() + 1);
    }

    private Optional<Credential> findCredential(long memberId) {
        try {
            return passwords.findActive(memberId);
        } catch (DataAccessException | TransactionException e) {
            throw notChanged("read", e);
        }
    }

    /** 시도 제한을 예약하고 현재 비밀번호를 대조한다. M-6({@link WithdrawalService})도 같은 규칙과 카운터를 쓴다. */
    void verifyCurrent(long memberId, String currentPassword, String hash, String clientIp) {
        LoginReservation reservation = rateLimiter.reservePasswordCheck(memberId, clientIp);
        // bcrypt는 72바이트 뒤를 비교하지 않으므로 대조 전에 거부한다.
        boolean encodable =
                currentPassword.getBytes(StandardCharsets.UTF_8).length <= MemberInputPolicy.PASSWORD_MAX_BYTES;
        if (!encodable || !matches(currentPassword, hash)) {
            throw new BusinessException(ErrorCode.INVALID_CURRENT_PASSWORD);
        }
        rateLimiter.refundLogin(reservation);
    }

    private boolean matches(String raw, String hash) {
        try {
            return passwordEncoder.matches(raw, hash);
        } catch (IllegalArgumentException e) {
            // 알 수 없는 해시 형식은 불일치로 처리한다.
            return false;
        }
    }

    /** 정상 반환은 커밋 확인이다. 커밋 전 실패와 커밋 호출 실패를 서로 다른 오류로 던진다. */
    private void commit(long memberId, int expectedAuthVersion, String newHash) {
        TransactionStatus transaction;
        try {
            transaction = transactionManager.getTransaction(
                    new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        } catch (DataAccessException | TransactionException e) {
            throw notChanged("begin", e);
        }
        int updated;
        try {
            updated = passwords.replacePassword(
                    memberId, expectedAuthVersion, newHash, LocalDateTime.now(clock.withZone(JpaAuditingConfig.KST)));
        } catch (RuntimeException e) {
            rollbackQuietly(transaction);
            throw notChanged("update", e);
        }
        if (updated != 1) {
            rollbackQuietly(transaction);
            throw unauthorized();
        }
        try {
            transactionManager.commit(transaction);
        } catch (RuntimeException e) {
            log.error(
                    "password change commit outcome unknown. cause={}",
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PASSWORD_CHANGE_OUTCOME_UNKNOWN);
        }
    }

    private void rollbackQuietly(TransactionStatus transaction) {
        try {
            transactionManager.rollback(transaction);
        } catch (RuntimeException e) {
            // 커밋을 보내지 않았으므로 연결이 닫히면 DB가 버린다.
            log.error("password change rollback failed. cause={}", e.getClass().getSimpleName());
        }
    }

    private Optional<TokenIssue> promote(AuthenticatedMember member, int newAuthVersion) {
        try {
            String refreshToken = refreshTokens.newToken(member.sessionId());
            // 승격 전에 서명해, 서명 실패가 쓸 수 없는 승격 세션을 남기지 않게 한다.
            IssuedAccessToken access = accessTokens.issue(member.memberId(), member.sessionId(), newAuthVersion);
            boolean promoted = sessions.promote(
                    member.sessionId(),
                    member.memberId(),
                    member.authVersion(),
                    newAuthVersion,
                    RefreshTokenCodec.hash(refreshToken),
                    clock.instant(),
                    refreshTtl);
            return promoted ? Optional.of(new TokenIssue(access, refreshToken, refreshTtl)) : Optional.empty();
        } catch (RuntimeException e) {
            // 비밀번호는 이미 커밋됐다. 어떤 실패도 ‘변경 안 됨’으로 보이면 안 된다.
            log.error(
                    "session promotion failed after password change. cause={}",
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static BusinessException notChanged(String step, RuntimeException e) {
        log.error(
                "password change failed before commit. step={} cause={}",
                step,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
    }

    private static BusinessException unauthorized() {
        return new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
    }
}
