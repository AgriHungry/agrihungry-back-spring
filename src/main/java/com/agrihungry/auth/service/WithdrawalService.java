package com.agrihungry.auth.service;

import com.agrihungry.auth.security.AuthenticatedMember;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository.Credential;
import com.agrihungry.member.service.MemberWithdrawalService;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * M-6 본인 재인증 뒤 {@link MemberWithdrawalService}를 부른다.
 *
 * <ul>
 *   <li>비밀번호 계정: 요청 access token의 {@code auth_version}과 같은 현재 해시로 대조한다. 대조 방식과 시도 제한은 M-5와 같고 카운터도 함께 쓴다. 대조한 버전은 탈퇴
 *       트랜잭션이 회원 행 잠금 안에서 다시 확인하므로, 그 사이의 비밀번호 변경·재설정이 있으면 401로 끝난다.
 *   <li>소셜 재인증: M-15~M-18이 없어 {@code reauthToken}을 발급하지도 검증하지도 않는다. 어떤 값이 와도 {@code REAUTH_TOKEN_INVALID}이고, 비밀번호 없는 계정은
 *       {@code REAUTH_REQUIRED}다.
 *   <li>저장소·트랜잭션 오류는 503 {@code AUTH_STATE_UNAVAILABLE}이다. 커밋 호출이 실패하면 탈퇴 여부를 알 수 없지만 M-6 계약에 별도 코드가 없다. 커밋됐다면 다시 보낸 요청은
 *       401이다.
 * </ul>
 *
 * 비밀번호·토큰·해시는 로그에 남기지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalService {

    private final MemberPasswordJdbcRepository passwords;
    private final PasswordChangeService passwordChecks;
    private final MemberWithdrawalService withdrawals;

    /** 정상 반환은 탈퇴가 커밋됐다는 뜻이다. */
    public void withdrawWithPassword(AuthenticatedMember member, String password, String clientIp) {
        Credential credential = guarded("read", () -> passwords.findActive(member.memberId()))
                .filter(found -> found.authVersion() == member.authVersion())
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        if (credential.passwordHash() == null) {
            throw new BusinessException(ErrorCode.REAUTH_REQUIRED);
        }
        passwordChecks.verifyCurrent(member.memberId(), password, credential.passwordHash(), clientIp);
        guarded("withdraw", () -> {
            withdrawals.withdraw(member.memberId(), member.authVersion());
            return null;
        });
    }

    /** 일회용 증명을 발급하는 경로가 아직 없으므로 항상 거부한다. */
    public void withdrawWithReauthToken() {
        throw new BusinessException(ErrorCode.REAUTH_TOKEN_INVALID);
    }

    private static <T> T guarded(String step, Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException | TransactionException e) {
            log.error("withdrawal failed. step={} cause={}", step, e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
        }
    }
}
