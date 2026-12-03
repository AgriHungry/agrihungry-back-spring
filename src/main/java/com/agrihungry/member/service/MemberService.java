package com.agrihungry.member.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.config.SignupConsentProperties;
import com.agrihungry.member.domain.Member;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.domain.MemberSignupConsent;
import com.agrihungry.member.dto.SignupRequest;
import com.agrihungry.member.repository.MemberRepository;
import com.agrihungry.member.repository.MemberSignupConsentRepository;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberService {

    private static final int MYSQL_DUPLICATE_ENTRY = 1062;
    private static final String UK_ACTIVE_EMAIL = "uk_member_active_email";
    private static final String UK_ACTIVE_NICKNAME = "uk_member_active_nickname";
    /** MySQL 중복 오류의 {@code for key 'table.index'}에서 인덱스 이름만 꺼낸다. */
    private static final Pattern DUPLICATE_KEY = Pattern.compile("for key '(?:[^'.]*\\.)?([^']+)'");

    private final MemberRepository memberRepository;
    private final MemberSignupConsentRepository consentRepository;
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
            memberRepository.saveAndFlush(member);
        } catch (DataIntegrityViolationException e) {
            throw translateDuplicate(e);
        }
        consentRepository.save(MemberSignupConsent.accepted(
                member, request.agreements().marketingAccepted(), documentVersion, LocalDateTime.now(clock)));
        return member;
    }

    /** 알려진 활성 이메일·닉네임 UNIQUE 위반만 도메인 예외로 바꾸고, 그 외는 그대로 던져 500으로 드러낸다. */
    private static RuntimeException translateDuplicate(DataIntegrityViolationException e) {
        boolean duplicateEntry = false;
        String constraint = null;
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ConstraintViolationException cve && cve.getConstraintName() != null) {
                constraint = keyName(cve.getConstraintName());
            }
            if (t instanceof SQLException sql && sql.getErrorCode() == MYSQL_DUPLICATE_ENTRY) {
                duplicateEntry = true;
                if (constraint == null && sql.getMessage() != null) {
                    Matcher m = DUPLICATE_KEY.matcher(sql.getMessage());
                    constraint = m.find() ? m.group(1) : null;
                }
            }
        }
        if (duplicateEntry) {
            if (UK_ACTIVE_EMAIL.equals(constraint)) {
                return new BusinessException(ErrorCode.EMAIL_DUPLICATED);
            }
            if (UK_ACTIVE_NICKNAME.equals(constraint)) {
                return new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
            }
        }
        return e;
    }

    private static String keyName(String constraintName) {
        return constraintName.substring(constraintName.lastIndexOf('.') + 1);
    }
}
