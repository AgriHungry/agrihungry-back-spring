package com.agrihungry.auth.service;

import com.agrihungry.auth.config.AuthProperties;
import com.agrihungry.auth.mail.PasswordResetDispatcher;
import com.agrihungry.auth.ratelimit.AuthRateLimiter;
import com.agrihungry.auth.session.PasswordResetStore;
import com.agrihungry.auth.session.PasswordResetStore.Proof;
import com.agrihungry.global.config.JpaAuditingConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.member.domain.MemberInputPolicy;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository;
import com.agrihungry.member.repository.MemberPasswordJdbcRepository.ResetTarget;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
 * A-10~A-12 비밀번호 재설정(docs/db/member-auth.md §3.11).
 *
 * <ul>
 *   <li>A-10: 대상이 아닌 이메일(없음·탈퇴·비밀번호 없는 계정)도 같은 제한·저장·응답을 거친다. 그 코드는 어떤 입력과도 일치하지 않으며 보내지 않는다.
 *   <li>A-12: 증명을 먼저 소비하고, 증명의 회원이 코드 발급 시점의 {@code auth_version}일 때만 해시 교체와 버전 증가를 한 트랜잭션에 커밋한다. 소비한 증명은 어떤
 *       실패에도 되살리지 않는다. 커밋 호출 실패는 결과 불명이다.
 * </ul>
 *
 * 트랜잭션 경계를 직접 다루므로 {@code @Transactional}을 붙이지 않는다. 이메일·코드·증명·비밀번호는 로그에 남기지 않는다.
 */
@Slf4j
@Service
public class PasswordResetService {

    private static final String HMAC = "HmacSHA256";
    private static final String KEY_LABEL = "agrihungry:password-reset-code:v1";
    private static final int TOKEN_BYTES = 32;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final MemberPasswordJdbcRepository passwords;
    private final PasswordResetStore store;
    private final PasswordResetDispatcher mail;
    private final AuthRateLimiter rateLimiter;
    private final PasswordEncoder passwordEncoder;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;
    private final SecretKeySpec codeKey;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetService(
            MemberPasswordJdbcRepository passwords,
            PasswordResetStore store,
            PasswordResetDispatcher mail,
            AuthRateLimiter rateLimiter,
            PasswordEncoder passwordEncoder,
            PlatformTransactionManager transactionManager,
            Clock clock,
            AuthProperties properties) {
        this.passwords = passwords;
        this.store = store;
        this.mail = mail;
        this.rateLimiter = rateLimiter;
        this.passwordEncoder = passwordEncoder;
        this.transactionManager = transactionManager;
        this.clock = clock;
        // 서명 키를 그대로 쓰지 않고 용도를 분리한 하위 키를 만든다.
        this.codeKey =
                new SecretKeySpec(hmac(new SecretKeySpec(properties.jwt().secretBytes(), HMAC), KEY_LABEL), HMAC);
    }

    /** A-10. 발송 수단이 없으면 이메일과 무관하게 503이며 아무 상태도 만들지 않는다. */
    public void requestCode(String email, String clientIp) {
        if (!mail.isAvailable()) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_UNAVAILABLE);
        }
        String normalized = MemberInputPolicy.normalizeEmail(email);
        rateLimiter.reservePasswordResetCode(normalized, clientIp);
        Optional<ResetTarget> target = findTarget(normalized);
        String code = "%06d".formatted(random.nextInt(1_000_000));
        String emailHash = sha256(normalized);
        // 대상이 아니면 6자리 코드와 겹칠 수 없는 난수를 서명해 저장한다.
        String mac = codeMac(emailHash, target.isPresent() ? code : randomToken());
        boolean saved = store.saveCode(
                emailHash,
                mac,
                target.map(ResetTarget::memberId).orElse(0L),
                target.map(ResetTarget::authVersion).orElse(0));
        if (saved && target.isPresent()) {
            mail.dispatch(normalized, code, () -> store.revokeCode(emailHash, mac));
        }
    }

    /** A-11. 만료는 {@code RESET_CODE_EXPIRED}, 그 밖의 실패는 {@code RESET_CODE_INVALID}다. @return 1회용 재설정 토큰 */
    public String verifyCode(String email, String code) {
        String emailHash = sha256(MemberInputPolicy.normalizeEmail(email));
        String token = randomToken();
        return switch (store.verifyCode(emailHash, codeMac(emailHash, code), sha256(token))) {
            case VERIFIED -> token;
            case INVALID -> throw new BusinessException(ErrorCode.RESET_CODE_INVALID);
            case EXPIRED -> throw new BusinessException(ErrorCode.RESET_CODE_EXPIRED);
        };
    }

    /**
     * A-12.
     *
     * @param newPassword 호출 전에 {@code @ValidPassword}로 검증한 값(검증 실패는 증명을 소비하지 않는다)
     */
    public void reset(String resetToken, String newPassword) {
        if (!TOKEN.matcher(resetToken).matches()) {
            throw invalidToken();
        }
        Proof proof = store.consumeProof(sha256(resetToken)).orElseThrow(PasswordResetService::invalidToken);
        // 증명 없이는 bcrypt 비용이 들지 않으며, 해시는 행 잠금 밖에서 만든다.
        commit(proof, passwordEncoder.encode(newPassword));
    }

    private Optional<ResetTarget> findTarget(String normalizedEmail) {
        try {
            return passwords.findResetTarget(normalizedEmail);
        } catch (DataAccessException | TransactionException e) {
            throw notChanged("read", e);
        }
    }

    private void commit(Proof proof, String newHash) {
        TransactionStatus transaction;
        try {
            transaction = transactionManager.getTransaction(
                    new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        } catch (DataAccessException | TransactionException e) {
            throw notChanged("begin", e);
        }
        int updated;
        try {
            updated = passwords.resetPassword(
                    proof.memberId(),
                    proof.authVersion(),
                    newHash,
                    LocalDateTime.now(clock.withZone(JpaAuditingConfig.KST)));
        } catch (RuntimeException e) {
            rollbackQuietly(transaction);
            throw notChanged("update", e);
        }
        if (updated != 1) {
            rollbackQuietly(transaction);
            throw invalidToken();
        }
        try {
            transactionManager.commit(transaction);
        } catch (RuntimeException e) {
            log.error(
                    "password reset commit outcome unknown. cause={}",
                    e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.PASSWORD_RESET_OUTCOME_UNKNOWN);
        }
    }

    private void rollbackQuietly(TransactionStatus transaction) {
        try {
            transactionManager.rollback(transaction);
        } catch (RuntimeException e) {
            // 커밋을 보내지 않았으므로 연결이 닫히면 DB가 버린다.
            log.error("password reset rollback failed. cause={}", e.getClass().getSimpleName());
        }
    }

    private String randomToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String codeMac(String emailHash, String code) {
        return HexFormat.of().formatHex(hmac(codeKey, emailHash + ":" + code));
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256을 사용할 수 없습니다.", e);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    private static BusinessException notChanged(String step, RuntimeException e) {
        log.error(
                "password reset failed before commit. step={} cause={}",
                step,
                e.getClass().getSimpleName());
        return new BusinessException(ErrorCode.AUTH_STATE_UNAVAILABLE);
    }

    private static BusinessException invalidToken() {
        return new BusinessException(ErrorCode.RESET_TOKEN_INVALID);
    }
}
