package com.agrihungry.member.service;

import com.agrihungry.auth.session.SocialSignupProofStore;
import com.agrihungry.auth.session.SocialSignupProofStore.Proof;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.config.SignupConsentProperties;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.domain.MemberSignupConsent;
import com.agrihungry.member.domain.SocialAccount;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.dto.SignupRequest;
import com.agrihungry.member.mapper.MemberMapper;
import com.agrihungry.member.mapper.MemberSignupConsentMapper;
import com.agrihungry.member.mapper.SocialAccountMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 소셜 최초 가입(A-9, W11)의 내부 서비스. 계정에 들어갈 제공자·subject·이메일은 요청이 아니라 가입 증명에서만 온다. HTTP 진입점은
 * {@code OAuthController}(증명 쿠키)와 {@code OAuthLoginService#signUp}(제공자 활성화 확인)이다.
 *
 * <h2>순서</h2>
 *
 * <ol>
 *   <li>증명을 <b>소비하지 않고</b> 확인한 뒤 닉네임·약관·문서 버전(W07과 같은 규칙)과 중복을 검사한다. 여기서 실패하면 증명은 남아 고쳐서 다시 보낼 수 있다.
 *   <li>증명을 원자적으로 소비한다. 같은 증명의 동시 요청은 하나만 통과한다.
 *   <li>회원·소셜 연결·가입 동의를 한 트랜잭션으로 저장한다. 최종 방어선은 활성 이메일·닉네임·{@code (provider, subject)} UNIQUE다.
 * </ol>
 *
 * 소비한 증명은 되살리지 않는다. 3단계가 실패하거나(검사 뒤의 경합 포함) 커밋 결과를 알 수 없으면 제공자 로그인부터 다시 해야 한다. 가입은 세션을 만들지 않으며
 * 비밀번호는 {@code NULL}이다. {@code email_verified_at}은 확인 대기 증명이 A-14에서 실제로 확인된 경우에만 그 확인 시각(증명에 원자적으로
 * 기록된 값)으로 채우고, 제공자 이메일로 가입했거나 확인 시각이 없는 증명이면 {@code NULL}이다(docs/db/member-auth.md §3.8-13).
 */
@Service
@RequiredArgsConstructor
public class SocialSignupService {

    private final SocialSignupProofStore proofs;
    private final MemberMapper members;
    private final SocialAccountMapper socialAccounts;
    private final MemberSignupConsentMapper consents;
    private final SignupConsentProperties consentProperties;
    private final DeadlockRetryTransaction tx;
    private final TransactionTemplate reads;
    private final Clock clock;

    /**
     * 정상 반환은 커밋됐다는 뜻이다. 바깥 트랜잭션 안에서는 증명 소비 뒤의 커밋을 보장할 수 없어 호출을 거부한다.
     *
     * @throws BusinessException {@code SIGNUP_TOKEN_INVALID}(없음·만료·사용됨, 이미 연결된 식별자), {@code EMAIL_VERIFICATION_REQUIRED}(확인
     *     대기 증명인데 A-14 전, 증명을 소비하지 않는다), {@code INVALID_INPUT}(닉네임 형식),
     *     {@code TERMS_REQUIRED}, {@code TERMS_VERSION_MISMATCH}, {@code SOCIAL_EMAIL_CONFLICT}, {@code NICKNAME_DUPLICATED},
     *     {@code AUTH_STATE_UNAVAILABLE}(증명 저장소 장애)
     */
    @Transactional(propagation = Propagation.NEVER)
    public Member signUp(String signupToken, String nickname, SignupRequest.Agreements agreements) {
        return signUp(signupToken, nickname, agreements, provider -> true);
    }

    /**
     * 위와 같고, 증명의 제공자가 {@code providerEnabled}를 통과하지 못하면 증명을 소비하지 않고 503 {@code OAUTH_UNAVAILABLE}로 거부한다. 제공자를 끈 뒤에
     * 남은 증명(최대 {@link SocialSignupProofStore#PROOF_TTL})으로 가입하지 못하게 한다.
     */
    @Transactional(propagation = Propagation.NEVER)
    public Member signUp(
            String signupToken,
            String nickname,
            SignupRequest.Agreements agreements,
            Predicate<SocialProvider> providerEnabled) {
        Proof pending = proofs.find(signupToken).orElseThrow(SocialSignupService::invalidProof);
        if (!providerEnabled.test(pending.provider())) {
            throw new BusinessException(ErrorCode.OAUTH_UNAVAILABLE);
        }
        if (!pending.emailVerified()) {
            throw new BusinessException(ErrorCode.EMAIL_VERIFICATION_REQUIRED);
        }
        if (nickname == null || !nickname.matches(MemberInputPolicy.NICKNAME_REGEX)) {
            throw new InvalidRequestException("nickname", MemberInputPolicy.NICKNAME_MESSAGE);
        }
        if (agreements == null || !agreements.requiredAccepted()) {
            throw new BusinessException(ErrorCode.TERMS_REQUIRED);
        }
        String documentVersion = consentProperties.verify(agreements.documentVersion());
        // 증명 발급 뒤에 같은 식별자나 이메일로 가입이 끝났을 수 있다. 트랜잭션 없이 동기화만 켜진 범위에서 매퍼를 부르면 커넥션이 범위가 끝날 때까지
        // 풀로 돌아가지 않아 쓰기 트랜잭션이 두 번째를 잡는다(docs/db/mybatis.md 9.1). 짧은 트랜잭션으로 감싸 반환한다. Redis 호출은 넣지 않는다.
        Existing existing = reads.execute(status -> new Existing(
                members.findByActiveSocialIdentity(pending.provider().name(), pending.subject())
                        .isPresent(),
                members.countActiveByEmail(pending.email()) > 0,
                members.countActiveByNickname(nickname) > 0));
        if (existing.identity()) {
            throw invalidProof();
        }
        if (existing.email()) {
            throw new BusinessException(ErrorCode.SOCIAL_EMAIL_CONFLICT);
        }
        if (existing.nickname()) {
            throw new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
        }

        Proof proof = proofs.consume(signupToken).orElseThrow(SocialSignupService::invalidProof);
        if (!proof.emailVerified()) {
            // 저장소는 확인 전 증명을 지우지 않는다. 확인 결과는 되돌아가지 않으므로 정상 흐름에서는 오지 않는다.
            throw new BusinessException(ErrorCode.EMAIL_VERIFICATION_REQUIRED);
        }
        try {
            return tx.execute(
                    "social-signup", () -> create(proof, nickname, agreements.marketingAccepted(), documentVersion));
        } catch (DataIntegrityViolationException e) {
            throw translateDuplicate(e);
        }
    }

    /** 한 시도. DB 쓰기만 한다(교착이면 처음부터 재시도되므로 저장할 객체도 여기서 새로 만든다). */
    private Member create(Proof proof, String nickname, boolean marketing, String documentVersion) {
        Member member = Member.builder()
                .email(proof.email())
                .emailVerifiedAt(verifiedAt(proof))
                .nickname(nickname)
                .build();
        members.insert(member, now());
        socialAccounts.insert(
                SocialAccount.builder()
                        .member(member)
                        .provider(proof.provider())
                        .subject(proof.subject())
                        // A-14로 확인한 주소는 제공자가 준 값이 아니다. 확인 대기 증명은 제공자 이메일을 저장하지 않는다.
                        .providerEmail(proof.emailCheck() ? null : proof.email())
                        .build(),
                now());
        consents.insert(
                MemberSignupConsent.accepted(member, marketing, documentVersion, LocalDateTime.now(clock)), now());
        return member;
    }

    /**
     * {@code email_verified_at}. A-14가 증명에 기록한 확인 시각(KST)이며 가입 시각이 아니다. 제공자 이메일(A-8 검증 주장만)·확인 시각이 없는 증명은
     * {@code NULL}이다.
     */
    private static LocalDateTime verifiedAt(Proof proof) {
        if (!proof.emailCheck() || proof.emailVerifiedAt() == null) {
            return null;
        }
        return LocalDateTime.ofInstant(proof.emailVerifiedAt(), ClockConfig.KST);
    }

    /** 생성·수정 시각. 시계의 시간대와 무관하게 KST다. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(ClockConfig.KST));
    }

    /** 알려진 UNIQUE 위반만 도메인 예외로 바꾸고, 그 외는 그대로 던져 500으로 드러낸다. */
    private static RuntimeException translateDuplicate(DataIntegrityViolationException e) {
        String key = DuplicateKeys.violatedKey(e).orElse("");
        return switch (key) {
            case DuplicateKeys.ACTIVE_EMAIL -> new BusinessException(ErrorCode.SOCIAL_EMAIL_CONFLICT);
            case DuplicateKeys.ACTIVE_NICKNAME -> new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
            case DuplicateKeys.ACTIVE_SOCIAL_IDENTITY -> invalidProof();
            default -> e;
        };
    }

    /** 사전 검사 결과. 조회 3개를 한 짧은 트랜잭션에서 읽고 판단은 트랜잭션 밖에서 한다. */
    private record Existing(boolean identity, boolean email, boolean nickname) {}

    private static BusinessException invalidProof() {
        return new BusinessException(ErrorCode.SIGNUP_TOKEN_INVALID);
    }
}
