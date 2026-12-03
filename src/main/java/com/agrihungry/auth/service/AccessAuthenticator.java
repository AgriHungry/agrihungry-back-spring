package com.agrihungry.auth.service;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.session.AuthSessionStore.SessionState;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.repository.MemberRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * 보호 요청의 access token 판정. JWT 서명·클레임 → Redis 세션 allowlist(sid·회원·authVersion 일치) → MySQL 회원 ACTIVE·authVersion 순서다.
 *
 * <p>{@code EXPIRED}는 <b>서명이 맞는 만료 토큰</b>이면서 세션이 살아 있고 회원이 활성이며 버전이 같을 때만 돌려준다. 그 밖의 만료 토큰은 {@code UNAUTHORIZED}라서
 * 폐기된 세션을 가진 클라이언트가 불필요하게 재발급을 시도하지 않는다. Redis·MySQL 조회 오류는 503 {@code AUTH_STATE_UNAVAILABLE}이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccessAuthenticator {

    private final AccessTokenService tokens;
    private final AuthSessionStore sessions;
    private final MemberRepository members;

    public Outcome authenticate(String bearerToken) {
        return tokens.verify(bearerToken).map(this::authenticate).orElse(Outcome.UNAUTHORIZED);
    }

    public Outcome authenticate(VerifiedAccessToken token) {
        Optional<SessionState> state = sessions.find(token.sessionId());
        if (state.isEmpty()
                || state.get().memberId() != token.memberId()
                || state.get().authVersion() != token.authVersion()) {
            return Outcome.UNAUTHORIZED;
        }
        Optional<Member> member = findMember(token.memberId());
        if (member.isEmpty() || !member.get().isActive() || member.get().getAuthVersion() != token.authVersion()) {
            return Outcome.UNAUTHORIZED;
        }
        if (token.expired()) {
            return Outcome.EXPIRED;
        }
        return Outcome.authenticated(new AuthenticatedMember(
                token.memberId(),
                token.sessionId(),
                token.authVersion(),
                member.get().getRole(),
                token.expiresAt()));
    }

    /** MySQL 회원 조회. 오류는 503으로 바꾼다. */
    public Optional<Member> findMember(long memberId) {
        try {
            return members.findById(memberId);
        } catch (DataAccessException | TransactionException e) {
            // 연결을 얻지 못하면 트랜잭션 시작 단계의 TransactionException이다.
            log.error("member lookup failed. cause={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    public enum Status {
        AUTHENTICATED,
        EXPIRED,
        UNAUTHORIZED
    }

    public record Outcome(Status status, AuthenticatedMember principal) {

        static final Outcome UNAUTHORIZED = new Outcome(Status.UNAUTHORIZED, null);
        static final Outcome EXPIRED = new Outcome(Status.EXPIRED, null);

        static Outcome authenticated(AuthenticatedMember principal) {
            return new Outcome(Status.AUTHENTICATED, principal);
        }

        public boolean isAuthenticated() {
            return status == Status.AUTHENTICATED;
        }
    }
}
