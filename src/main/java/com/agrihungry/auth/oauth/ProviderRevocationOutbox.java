package com.agrihungry.auth.oauth;

import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Status;
import com.agrihungry.auth.mapper.ProviderRevocationOutboxMapper.Stored;
import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.member.domain.SocialProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 제공자 연결 폐기 의무를 outbox에 기록한다(SCRUM-27 §10.2). {@code MemberWithdrawalService}의 탈퇴 트랜잭션이 폐기 기록이 켜졌을 때만
 * ({@code app.oauth.revocation.worker.enabled=true}, {@link ProviderTokenCipher} 빈 있음) 부른다(3단계). 빈 자체는 작업자 설정·키와 무관하게 항상 있으며 키·외부
 * 호출이 필요 없다.
 *
 * <ul>
 *   <li>{@link Propagation#MANDATORY}: 호출자 트랜잭션에 참여한다. 탈퇴가 롤백되면 기록도 사라진다. 트랜잭션 밖에서 부르면 {@code IllegalTransactionStateException}.
 *   <li>회원·제공자당 한 행(멱등). 이미 있으면 <b>기존 행을 그대로 둔다</b>: 새 암호문으로 덮어쓰지 않고(앞서 받은 token을 잃지 않는다) 결과로 알린다.
 * </ul>
 *
 * 암호문·subject는 로그·예외 메시지에 넣지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProviderRevocationOutbox {

    private static final Pattern KEY_VERSION = Pattern.compile("v([1-9][0-9]{0,5}):[A-Za-z0-9_:-]+");
    private static final int MAX_CIPHERTEXT_CHARS = 8208;
    private static final int MAX_SUBJECT_CHARS = 255;

    private final ProviderRevocationOutboxMapper outbox;
    private final Clock clock;

    public enum RecordResult {
        /** 저장된 행이 이 요청과 같다(새로 넣었거나 같은 값으로 다시 부름). */
        RECORDED,
        /** 같은 subject의 행이 이미 있어 그대로 두었다(다른 암호문·종류여도 덮어쓰지 않는다). */
        ALREADY_RECORDED,
        /** 같은 회원·제공자에 다른 subject의 행이 있어 그대로 두었다. 호출자 버그 신호다. */
        SUBJECT_MISMATCH
    }

    /**
     * 폐기할 token이 있는 연결. 커밋 뒤 작업자가 처리한다.
     *
     * @param tokenCiphertext {@link ProviderTokenCipher#encrypt}의 결과(같은 회원·제공자)
     * @param tokenIssuedAt M-16에서 token을 받은 서버 시각. 보관 상한(50분)의 기준이다. 지금보다 미래면 거부한다
     * @throws IllegalArgumentException 입력이 비었거나 형식이 틀리거나 {@code tokenIssuedAt}이 미래(값은 메시지에 없다)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RecordResult recordPending(
            long memberId, SocialProvider provider, String subject, String tokenCiphertext, Instant tokenIssuedAt) {
        requireIdentity(memberId, provider, subject);
        Objects.requireNonNull(tokenIssuedAt, "tokenIssuedAt");
        int keyVersion = keyVersion(tokenCiphertext);
        LocalDateTime now = now();
        LocalDateTime issuedAt =
                LocalDateTime.ofInstant(tokenIssuedAt, ClockConfig.KST).truncatedTo(ChronoUnit.MICROS);
        if (issuedAt.isAfter(now)) {
            // 서버가 M-16에서 찍는 값이라 미래일 수 없다. 받아 두면 보관 상한(수령 + 50분)이 그만큼 밀려 암호문이 오래 남는다.
            throw new IllegalArgumentException("token issued time must not be in the future");
        }
        outbox.insertIfAbsent(
                memberId, provider.name(), subject, tokenCiphertext, keyVersion, issuedAt, Status.PENDING, now, now);
        return compare(memberId, provider, subject, Status.PENDING, tokenCiphertext);
    }

    /** token이 없는 활성 연결(비밀번호 탈퇴·재인증하지 않은 다른 제공자 등). 제공자를 부를 수 없으며 집계용으로만 남는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public RecordResult recordNeedsReauth(long memberId, SocialProvider provider, String subject) {
        requireIdentity(memberId, provider, subject);
        LocalDateTime now = now();
        outbox.insertIfAbsent(memberId, provider.name(), subject, null, null, null, Status.NEEDS_REAUTH, null, now);
        return compare(memberId, provider, subject, Status.NEEDS_REAUTH, null);
    }

    private RecordResult compare(
            long memberId, SocialProvider provider, String subject, Status status, String tokenCiphertext) {
        Stored stored = outbox.selectByMemberAndProvider(memberId, provider.name())
                .orElseThrow(() -> new IllegalStateException("provider revocation outbox row missing after insert"));
        if (!stored.subject().equals(subject)) {
            log.warn(
                    "provider revocation already recorded with another subject; kept. id={} provider={}",
                    stored.id(),
                    provider);
            return RecordResult.SUBJECT_MISMATCH;
        }
        if (stored.status().equals(status.name()) && Objects.equals(stored.tokenCiphertext(), tokenCiphertext)) {
            return RecordResult.RECORDED;
        }
        log.info(
                "provider revocation already recorded; kept. id={} provider={} status={}",
                stored.id(),
                provider,
                stored.status());
        return RecordResult.ALREADY_RECORDED;
    }

    private static void requireIdentity(long memberId, SocialProvider provider, String subject) {
        boolean validSubject = subject != null && !subject.isEmpty() && subject.length() <= MAX_SUBJECT_CHARS;
        if (memberId <= 0 || provider == null || !validSubject) {
            throw new IllegalArgumentException("member id, provider and subject (1..255 chars) are required");
        }
    }

    /** 봉투의 키 버전. 암호문 자체의 검증은 복호화(작업자)가 한다. */
    private static int keyVersion(String tokenCiphertext) {
        Matcher matcher = tokenCiphertext == null || tokenCiphertext.length() > MAX_CIPHERTEXT_CHARS
                ? null
                : KEY_VERSION.matcher(tokenCiphertext);
        if (matcher == null || !matcher.matches()) {
            throw new IllegalArgumentException("token ciphertext must be a provider token cipher envelope");
        }
        return Integer.parseInt(matcher.group(1));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
