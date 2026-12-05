package com.agrihungry.auth.service;

import com.agrihungry.auth.service.AuthService.TokenIssue;
import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.repository.MemberRepository;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 검증을 마친 제공자 식별 결과의 계정 분기(A-8, W11). HTTP 콜백·리다이렉트·쿠키는 {@link OAuthLoginService}와 컨트롤러가 맡는다.
 *
 * <ol>
 *   <li>식별 값이 쓸 수 없는 형태면 {@code FAILED}.
 *   <li>활성 {@code (provider, subject)} 연결이 있으면 그 회원의 새 세션({@code SUCCESS}). 이메일은 보지 않는다.
 *   <li>이메일이 없거나, 검증을 확인할 수 없거나, 가입 이메일 형식이 아니면 {@code NEED_EMAIL_VERIFICATION}.
 *   <li>같은 이메일의 활성 회원이 있으면 {@code EMAIL_CONFLICT}. <b>자동으로 연결하지 않는다.</b>
 *   <li>그 밖에는 일회용 가입 증명을 발급한다({@code NEED_PROFILE}).
 * </ol>
 *
 * 저장소 장애는 결과 값으로 바꾸지 않고 예외로 던진다(Redis는 503 {@code AUTH_STATE_UNAVAILABLE}).
 */
@Service
@RequiredArgsConstructor
public class SocialLoginService {

    /**
     * 공백 없는 출력 가능 ASCII 1~255자(OIDC {@code sub}의 상한). {@code social_account.subject}의 {@code utf8mb4_bin}은 뒤 공백을 무시하고 비교하므로 공백이 든
     * 값은 받지 않는다.
     */
    private static final Pattern SUBJECT = Pattern.compile("[\\x21-\\x7E]{1,255}");

    private final MemberRepository members;
    private final AuthService authService;
    private final SocialSignupProofStore signupProofs;

    public SocialLoginResult handle(VerifiedProviderIdentity identity) {
        if (identity == null
                || identity.provider() == null
                || identity.subject() == null
                || !SUBJECT.matcher(identity.subject()).matches()) {
            return SocialLoginResult.of(Status.FAILED);
        }
        Optional<Member> linked =
                members.findByActiveSocialIdentity(identity.provider().name(), identity.subject());
        if (linked.isPresent()) {
            return logIn(linked.get());
        }
        if (!identity.emailVerified() || !MemberInputPolicy.isValidEmail(identity.email())) {
            return SocialLoginResult.of(Status.NEED_EMAIL_VERIFICATION);
        }
        String email = MemberInputPolicy.normalizeEmail(identity.email());
        if (members.countActiveByEmail(email) > 0) {
            return SocialLoginResult.of(Status.EMAIL_CONFLICT);
        }
        String signupToken = signupProofs.issue(identity.provider(), identity.subject(), email);
        return new SocialLoginResult(Status.NEED_PROFILE, null, signupToken);
    }

    private SocialLoginResult logIn(Member member) {
        // 탈퇴는 연결 해제를 같은 트랜잭션에서 하므로 비활성 회원의 활성 연결은 정상 상태가 아니다. 세션을 만들지 않는다.
        if (!member.isActive()) {
            return SocialLoginResult.of(Status.FAILED);
        }
        return authService
                .openSession(member)
                .map(session -> new SocialLoginResult(Status.SUCCESS, session, null))
                .orElseGet(() -> SocialLoginResult.of(Status.FAILED));
    }

    /** API v2 A-8의 콜백 상태. */
    public enum Status {
        SUCCESS,
        NEED_PROFILE,
        NEED_EMAIL_VERIFICATION,
        EMAIL_CONFLICT,
        FAILED
    }

    /**
     * 분기 결과. 토큰 원문은 호출자(콜백)가 쿠키로만 내보내고 리다이렉트 URL에는 {@code status}만 넣는다.
     *
     * @param session {@code SUCCESS}일 때만 있다
     * @param signupToken {@code NEED_PROFILE}일 때만 있는 가입 증명 원문
     */
    public record SocialLoginResult(Status status, TokenIssue session, String signupToken) {

        static SocialLoginResult of(Status status) {
            return new SocialLoginResult(status, null, null);
        }

        @Override
        public String toString() {
            return "SocialLoginResult[status=" + status + "]";
        }
    }
}
