package com.agrihungry.member.service;

import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.config.SignupConsentProperties;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.domain.MemberSignupConsent;
import com.agrihungry.member.dto.SignupRequest;
import com.agrihungry.member.mapper.MemberMapper;
import com.agrihungry.member.mapper.MemberSignupConsentMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberService {

    private final MemberMapper memberRepository;
    private final MemberSignupConsentMapper consentRepository;
    private final SignupConsentProperties consentProperties;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    /** 입력 이메일은 컨트롤러에서 이미 검증된 값이어야 한다. 활성 회원 기준으로만 중복을 본다. */
    @Transactional(readOnly = true)
    public boolean isEmailAvailable(String email) {
        return memberRepository.countActiveByEmail(MemberInputPolicy.normalizeEmail(email)) == 0;
    }

    @Transactional(readOnly = true)
    public boolean isNicknameAvailable(String nickname) {
        return memberRepository.countActiveByNickname(nickname) == 0;
    }

    /** 회원과 약관 동의 기록을 한 트랜잭션으로 저장한다. 로그인·세션은 만들지 않는다. */
    @Transactional
    public Member signUp(SignupRequest request) {
        if (request.agreements() == null || !request.agreements().requiredAccepted()) {
            throw new BusinessException(ErrorCode.TERMS_REQUIRED);
        }
        String documentVersion = consentProperties.verify(request.agreements().documentVersion());
        String email = MemberInputPolicy.normalizeEmail(request.email());
        // 먼저 확인해 흔한 중복은 DB 오류 없이 처리한다. 동시 요청은 아래 UNIQUE 위반 변환이 최종 방어선이다.
        if (memberRepository.countActiveByEmail(email) > 0) {
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED);
        }
        if (memberRepository.countActiveByNickname(request.nickname()) > 0) {
            throw new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
        }

        Member member = Member.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(request.password()))
                .nickname(request.nickname())
                .build();
        try {
            memberRepository.insert(member, now());
        } catch (DataIntegrityViolationException e) {
            throw translateDuplicate(e);
        }
        consentRepository.insert(
                MemberSignupConsent.accepted(
                        member, request.agreements().marketingAccepted(), documentVersion, LocalDateTime.now(clock)),
                now());
        return member;
    }

    /** 생성·수정 시각. 시계의 시간대와 무관하게 KST다. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(JpaAuditingConfig.KST));
    }

    /** 알려진 활성 이메일·닉네임 UNIQUE 위반만 도메인 예외로 바꾸고, 그 외는 그대로 던져 500으로 드러낸다. */
    private static RuntimeException translateDuplicate(DataIntegrityViolationException e) {
        String key = DuplicateKeys.violatedKey(e).orElse("");
        return switch (key) {
            case DuplicateKeys.ACTIVE_EMAIL -> new BusinessException(ErrorCode.EMAIL_DUPLICATED);
            case DuplicateKeys.ACTIVE_NICKNAME -> new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
            default -> e;
        };
    }
}
