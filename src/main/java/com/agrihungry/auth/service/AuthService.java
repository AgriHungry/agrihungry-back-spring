package com.agrihungry.auth.service;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.ratelimit.AuthRateLimiter.LoginReservation;
import com.agrihungry.auth.session.AuthSessionStore;
import com.agrihungry.auth.session.AuthSessionStore.RotateResult;
import com.agrihungry.auth.session.AuthSessionStore.SessionState;
import com.agrihungry.auth.token.AccessTokenService;
import com.agrihungry.auth.token.AccessTokenService.IssuedAccessToken;
import com.agrihungry.auth.token.AccessTokenService.VerifiedAccessToken;
import com.agrihungry.auth.token.RefreshTokenCodec;
import com.agrihungry.auth.token.RefreshTokenCodec.ParsedRefreshToken;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.repository.MemberRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * A-4 로그인, A-5 재발급, A-6 현재 기기 로그아웃. 비밀번호·토큰·해시는 로그와 예외 메시지에 남기지 않는다.
 *
 * <p>로그인은 계정이 없거나 비활성이거나 비밀번호가 없어도 같은 bcrypt 비용을 쓰고 같은 401 {@code AUTH_INVALID_CREDENTIALS}로 응답한다.
 */
@Slf4j
@Service
public class AuthService {

    private static final String DUMMY_PLAIN = "dummy-password-for-constant-work";

    private final MemberRepository members;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenService accessTokens;
    private final RefreshTokenCodec refreshTokens;
    private final AuthSessionStore sessions;
    private final AccessAuthenticator authenticator;
    private final AuthRateLimiter rateLimiter;
    private final Clock clock;
    private final Duration refreshTtl;
    private final String dummyHash;

    public AuthService(
            MemberRepository members,
            PasswordEncoder passwordEncoder,
            AccessTokenService accessTokens,
            RefreshTokenCodec refreshTokens,
            AuthSessionStore sessions,
            AccessAuthenticator authenticator,
            AuthRateLimiter rateLimiter,
            Clock clock,
            AuthProperties properties) {
        this.members = members;
        this.passwordEncoder = passwordEncoder;
        this.accessTokens = accessTokens;
        this.refreshTokens = refreshTokens;
        this.sessions = sessions;
        this.authenticator = authenticator;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.refreshTtl = properties.refresh().ttl();
        this.dummyHash = passwordEncoder.encode(DUMMY_PLAIN);
    }

    // ---- A-4 ----

    public TokenIssue login(String email, String password, String clientIp) {
        String normalized = MemberInputPolicy.normalizeEmail(email);
        // 검증 전에 원자적으로 예약한다. 429·503이면 여기서 끝난다(우회 없음).
        LoginReservation reservation = rateLimiter.reserveLogin(normalized, clientIp);
        boolean credentialFailure = false;
        try {
            Optional<Member> found = findActiveByEmail(normalized);
            boolean encodable =
                    password.getBytes(StandardCharsets.UTF_8).length <= MemberInputPolicy.PASSWORD_MAX_BYTES;
            boolean eligible =
                    found.isPresent() && found.get().isActive() && found.get().getPasswordHash() != null && encodable;
            String hash = eligible ? found.get().getPasswordHash() : dummyHash;
            String candidate = encodable ? password : DUMMY_PLAIN;
            boolean matches = matches(candidate, hash);
            if (!eligible || !matches) {
                credentialFailure = true;
                throw new BusinessException(ErrorCode.AUTH_INVALID_CREDENTIALS);
            }
            // 빈 값이면 위의 활성 확인 뒤에 탈퇴가 커밋되고 세션 정리까지 실행된 것이다. 탈퇴 계정의 로그인과 같은 응답이다.
            return openSession(found.get())
                    .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_INVALID_CREDENTIALS));
        } finally {
            if (!credentialFailure) {
                rateLimiter.refundLogin(reservation);
            }
        }
    }

    /**
     * 본인 확인(비밀번호 또는 검증된 소셜 식별)을 마친 활성 회원의 새 기기 세션. 확인은 호출자의 책임이므로 이 패키지 밖에 열지 않는다.
     *
     * @return 탈퇴 정리가 닫은 회원이면 아무것도 만들지 않고 빈 값
     */
    Optional<TokenIssue> openSession(Member member) {
        String sessionId = refreshTokens.newSessionId();
        String refreshToken = refreshTokens.newToken(sessionId);
        Instant now = clock.instant();
        boolean created = sessions.create(
                sessionId,
                member.getId(),
                member.getAuthVersion(),
                RefreshTokenCodec.hash(refreshToken),
                now,
                refreshTtl);
        if (!created) {
            return Optional.empty();
        }
        IssuedAccessToken access = accessTokens.issue(member.getId(), sessionId, member.getAuthVersion());
        return Optional.of(new TokenIssue(access, refreshToken, refreshTtl));
    }

    // ---- A-5 ----

    public TokenIssue refresh(String refreshCookie) {
        ParsedRefreshToken presented = refreshTokens.parse(refreshCookie).orElseThrow(AuthService::unauthorized);
        SessionState state = sessions.find(presented.sessionId()).orElseThrow(AuthService::unauthorized);

        boolean current = MessageDigest.isEqual(
                state.refreshHash().getBytes(StandardCharsets.UTF_8),
                presented.hash().getBytes(StandardCharsets.UTF_8));
        int expectedVersion = -1; // 현재 해시가 아니면 회전이 불가능하다(재사용 판정만 한다).
        if (current) {
            Optional<Member> member = authenticator.findMember(state.memberId());
            if (member.isEmpty() || !member.get().isActive() || member.get().getAuthVersion() != state.authVersion()) {
                sessions.revokeQuietly(presented.sessionId(), state.memberId(), state.authVersion());
                throw unauthorized();
            }
            expectedVersion = state.authVersion();
        }

        String newToken = refreshTokens.newToken(presented.sessionId());
        RotateResult result = sessions.rotate(
                presented.sessionId(),
                state.memberId(),
                presented.hash(),
                RefreshTokenCodec.hash(newToken),
                expectedVersion,
                clock.instant(),
                refreshTtl);
        return switch (result) {
            case ROTATED ->
                new TokenIssue(
                        accessTokens.issue(state.memberId(), presented.sessionId(), state.authVersion()),
                        newToken,
                        refreshTtl);
            case REUSED -> throw new BusinessException(ErrorCode.AUTH_REFRESH_REUSED);
            case REJECTED -> throw unauthorized();
        };
    }

    // ---- A-6 ----

    /**
     * 현재 기기 세션만 폐기한다(D05). 사용할 수 있는 자격 증명은 ‘만료되지 않은 access token’과 ‘현재 해시가 일치하는 refresh token’이며 각각 세션 존재·회원 활성·버전 일치를
     * 확인한다. 하나만 usable이면 그 세션, 둘 다 같은 sid면 한 번만 폐기, 서로 다른 sid면 400, 없으면 아무것도 하지 않는다(호출자가 204·쿠키 삭제).
     */
    public void logout(String bearerToken, String refreshCookie) {
        Usable byAccess = usableByAccess(bearerToken);
        Usable byRefresh = usableByRefresh(refreshCookie);

        if (byAccess != null && byRefresh != null && !byAccess.sessionId().equals(byRefresh.sessionId())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "서로 다른 세션의 인증 정보가 함께 전달되었습니다.");
        }
        Usable target = byAccess != null ? byAccess : byRefresh;
        if (target == null) {
            return;
        }
        // 자격 증명은 위에서 실제 제시 값(해시·서명)으로 이미 검증했다. 그 뒤 refresh가 회전해도 같은 세션이므로, 안정적인
        // sid + 회원 + authVersion만 대조해 폐기한다(현재 refresh 해시는 다시 보지 않는다). 검증되지 않은 refresh로는 여기까지 오지 않는다.
        sessions.revoke(target.sessionId(), target.memberId(), null, target.authVersion());
    }

    private Usable usableByAccess(String bearerToken) {
        Optional<VerifiedAccessToken> verified = accessTokens.verify(bearerToken);
        // 만료 토큰만으로는 폐기할 수 없다.
        if (verified.isEmpty() || verified.get().expired()) {
            return null;
        }
        if (!authenticator.authenticate(verified.get()).isAuthenticated()) {
            return null;
        }
        return new Usable(
                verified.get().sessionId(),
                verified.get().memberId(),
                verified.get().authVersion(),
                null);
    }

    private Usable usableByRefresh(String refreshCookie) {
        Optional<ParsedRefreshToken> parsed = refreshTokens.parse(refreshCookie);
        if (parsed.isEmpty()) {
            return null;
        }
        Optional<SessionState> state = sessions.find(parsed.get().sessionId());
        if (state.isEmpty()
                || !MessageDigest.isEqual(
                        state.get().refreshHash().getBytes(StandardCharsets.UTF_8),
                        parsed.get().hash().getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        Optional<Member> member = authenticator.findMember(state.get().memberId());
        if (member.isEmpty()
                || !member.get().isActive()
                || member.get().getAuthVersion() != state.get().authVersion()) {
            return null;
        }
        return new Usable(
                parsed.get().sessionId(),
                state.get().memberId(),
                state.get().authVersion(),
                parsed.get().hash());
    }

    // ---- 내부 ----

    private Optional<Member> findActiveByEmail(String normalizedEmail) {
        try {
            return members.findActiveByEmail(normalizedEmail);
        } catch (DataAccessException e) {
            log.error("member lookup failed. cause={}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }

    private boolean matches(String raw, String hash) {
        try {
            return passwordEncoder.matches(raw, hash);
        } catch (IllegalArgumentException e) {
            // 알 수 없는 해시 형식. 계정 상태를 드러내지 않도록 불일치로 처리한다.
            return false;
        }
    }

    private static BusinessException unauthorized() {
        return new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
    }

    private record Usable(String sessionId, long memberId, int authVersion, String refreshHash) {}

    /** 로그인·재발급 결과. refresh token 원문은 쿠키로만 내보낸다. */
    public record TokenIssue(IssuedAccessToken access, String refreshToken, Duration refreshTtl) {

        @Override
        public String toString() {
            return "TokenIssue[refreshTtl=" + refreshTtl + "]";
        }
    }
}
