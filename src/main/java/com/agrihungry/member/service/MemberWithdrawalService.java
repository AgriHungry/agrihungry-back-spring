package com.agrihungry.member.service;

import com.agrihungry.auth.oauth.ProviderRevocationOutbox;
import com.agrihungry.auth.oauth.ProviderRevocationOutbox.RecordResult;
import com.agrihungry.auth.oauth.ProviderTokenCipher;
import com.agrihungry.auth.oauth.ProviderTokenCustody;
import com.agrihungry.auth.session.WithdrawnSessionCleanup;
import com.agrihungry.challenge.mapper.ChallengeParticipationMapper;
import com.agrihungry.challenge.service.ChallengeImageCleanup;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper.ActiveSocialLink;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.ProfileImageLock;
import com.agrihungry.post.mapper.PostLikeMapper;
import com.agrihungry.subscription.service.SubscriptionWithdrawal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 탈퇴의 DB 트랜잭션(W13, SCRUM-27). 제공자와 무관한 내부 서비스다.
 *
 * <p><b>호출 전제:</b> 호출자가 본인 재인증(비밀번호 또는 일회용 {@code reauthToken})과 동의를 이미 확인했어야 한다. 이 서비스는 증명을 대조하지 않는다. 비밀번호로 재인증한
 * 호출자(M-6)는 {@link #withdraw(long, int)}로 대조한 {@code auth_version}을 넘겨 잠금 안에서 다시 확인받는다. 제공자 연결 폐기 호출과 SSE 연결의 즉시 종료는
 * 여기에 없다(docs/db/member-auth.md의 ‘탈퇴 DB 트랜잭션’). 폐기 <b>의무 기록</b>(SCRUM-27 3단계)은 {@code app.oauth.revocation.worker.enabled=true}일
 * 때만 같은 트랜잭션에서 남기고(아래 1-1), 제공자 호출은 커밋 뒤 작업자({@code ProviderRevocationWorker})만 한다. 꺼져 있으면(기본) 이전과 같다. prod에서
 * 소셜 재인증을 켜려면 이 기록·작업자가 실제로 켜져 있어야 한다(SCRUM-27 4단계 {@code WithdrawalReauthSettings}). 이 서비스의 트랜잭션 내용은 4단계에서 바뀌지
 * 않았다.
 *
 * <h2>한 트랜잭션</h2>
 *
 * <ol>
 *   <li>회원 행 {@code FOR UPDATE} → 활성 확인(아니면 401 {@code AUTH_UNAUTHORIZED}). 관계를 지우기 전에 잠가야 진행 중인 팔로우·좋아요·게시글·프로필 쓰기와
 *       직렬화된다(docs/db/follow.md §7.4). 같은 회원의 중복·동시 탈퇴는 여기서 하나만 통과한다.
 *   <li>1-1. (폐기 기록이 켜졌을 때) 해제 전 활성 소셜 연결마다 {@link ProviderRevocationOutbox} 한 행: 증명과 같은 제공자·식별자이고 암호문이 있으면
 *       {@code PENDING}, 그 밖에는 {@code NEEDS_REAUTH}.
 *   <li>프로필 이미지 키·URL 해제와 이전 객체 삭제 기록({@link ProfileImageCleanup#record}).
 *   <li>{@code WITHDRAWN} 전환(활성 이메일·닉네임 유일성 해제)과 소셜 연결 해제.
 *   <li>Redis 세션 정리 의도 기록({@link WithdrawnSessionCleanup#record}).
 *   <li>이 회원이 누른 좋아요와 양방향 팔로우 관계 hard delete. 작성한 게시글·댓글은 건드리지 않는다.
 *   <li>이 회원의 챌린지 인증·참여 행 hard delete(SCRUM-112)와 인증 사진 삭제 기록({@link ChallengeImageCleanup#record}, 삭제는 스케줄러). 회원 잠금 뒤에 하므로 참여·인증
 *       쓰기(회원 공유 잠금 → 챌린지 → 참여 → 인증)와 직렬화된다. 등록한 챌린지는 건드리지 않는다.
 *   <li>살아 있는 유료 구독 종료와 빌링키 삭제 필요 표시({@link SubscriptionWithdrawal#record}). 결제사의 빌링키 삭제는 커밋 뒤에 한 번 시도한다. 자동 환불은 하지 않는다.
 * </ol>
 *
 * <h2>교착과 부수 효과</h2>
 *
 * 맞팔로우한 두 회원이 동시에 탈퇴하면 서로의 관계 행을 기다려 교착할 수 있으므로 {@link DeadlockRetryTransaction}으로 트랜잭션 전체를 다시 실행한다. 재시도가
 * 모두 교착이면 예외가 나가고 커밋된 쓰기는 없다. Redis 세션 정리와 저장소 객체 삭제는 커밋 뒤에만 하며, 실패하거나 커밋 결과를 알 수 없으면 대기열 기록을 작업자가
 * 처리한다. 인증 차단은 커밋된 {@code WITHDRAWN}이 하므로 두 정리의 실패는 탈퇴 결과를 바꾸지 않는다. 바깥 트랜잭션 안에서는 재시도할 수 없고 커밋 전에 지우게 되므로
 * 호출을 거부한다.
 */
@Service
@RequiredArgsConstructor
public class MemberWithdrawalService {

    private final ProfileMapper profiles;
    private final MemberPasswordMapper passwords;
    private final FollowMapper follows;
    private final PostLikeMapper likes;
    private final ProfileImageCleanup cleanup;
    private final ChallengeParticipationMapper challengeParticipations;
    private final ChallengeImageCleanup challengeCleanup;
    private final WithdrawnSessionCleanup sessionCleanup;
    private final DeadlockRetryTransaction tx;
    private final Clock clock;
    private final ProviderRevocationOutbox revocations;
    private final SubscriptionWithdrawal subscriptions;

    /** 폐기 작업자 설정이 만든 암호화 빈. 있으면 폐기 기록이 켜진 것이다(이 서비스는 복호화·암호화하지 않는다). */
    private final ObjectProvider<ProviderTokenCipher> revocationCipher;

    /**
     * 재인증을 마친 본인을 탈퇴시킨다. 정상 반환은 커밋됐다는 뜻이다.
     *
     * @throws BusinessException 활성 회원이 아니면(이미 탈퇴 포함) {@code AUTH_UNAUTHORIZED}
     */
    @Transactional(propagation = Propagation.NEVER)
    public void withdraw(long memberId) {
        run(memberId, OptionalInt.empty());
    }

    /**
     * {@link #withdraw(long)}와 같되, 매 시도에서 회원 행을 잠근 뒤 {@code auth_version}이 재인증에 쓴 값과 같은지 확인한다.
     *
     * @throws BusinessException 활성 회원이 아니거나 그 사이 버전이 바뀌었으면 {@code AUTH_UNAUTHORIZED}
     */
    @Transactional(propagation = Propagation.NEVER)
    public void withdraw(long memberId, int verifiedAuthVersion) {
        run(memberId, OptionalInt.of(verifiedAuthVersion));
    }

    /**
     * 소셜 재인증(M-6 {@code reauthToken}) 경로. {@link #withdraw(long, int)}에 더해 같은 잠금 안에서 증명에 묶인 제공자 식별자가 아직 이 회원의 활성 연결인지
     * 확인한다. <b>호출 전제:</b> 일회용 증명을 이미 소비했다.
     *
     * @throws BusinessException 활성 회원이 아니거나 버전이 바뀌었으면 {@code AUTH_UNAUTHORIZED}, 연결이 없으면 {@code REAUTH_TOKEN_INVALID}
     */
    @Transactional(propagation = Propagation.NEVER)
    public void withdraw(long memberId, int verifiedAuthVersion, SocialProvider provider, String subject) {
        run(memberId, OptionalInt.of(verifiedAuthVersion), provider, subject, null);
    }

    /**
     * {@link #withdraw(long, int, SocialProvider, String)}에 증명이 옮겨 온 폐기용 token 암호문을 더한다(SCRUM-27 3단계). 폐기 기록이 켜져 있으면 같은 트랜잭션에서
     * 증명의 제공자·식별자와 정확히 같은 활성 연결은 {@code PENDING}(암호문 있음), 나머지 활성 연결은 {@code NEEDS_REAUTH}로 기록한다. 원문 token은 받지 않는다.
     *
     * @param custody 증명의 암호문·수령 시각. 캡처가 꺼져 있었거나 이전 증명이면 {@code null}(그 연결도 {@code NEEDS_REAUTH})
     * @throws BusinessException {@link #withdraw(long, int, SocialProvider, String)}와 같다. 증명 제공자의 기존 폐기 기록이 다른 식별자면
     *     {@code REAUTH_TOKEN_INVALID}(전체 롤백)
     */
    @Transactional(propagation = Propagation.NEVER)
    public void withdraw(
            long memberId,
            int verifiedAuthVersion,
            SocialProvider provider,
            String subject,
            ProviderTokenCustody custody) {
        run(memberId, OptionalInt.of(verifiedAuthVersion), provider, subject, custody);
    }

    private void run(long memberId, OptionalInt verifiedAuthVersion) {
        run(memberId, verifiedAuthVersion, null, null, null);
    }

    private void run(
            long memberId,
            OptionalInt verifiedAuthVersion,
            SocialProvider provider,
            String subject,
            ProviderTokenCustody custody) {
        // 한 호출 안의 모든 재시도가 같은 판단을 쓴다. 꺼져 있으면(기본) 폐기 기록을 하지 않고 기존 탈퇴와 같다.
        boolean recordRevocations = revocationCipher.getIfAvailable() != null;
        Recorded recorded = tx.execute(
                "member-withdrawal",
                () -> withdrawOnce(memberId, verifiedAuthVersion, provider, subject, custody, recordRevocations));
        sessionCleanup.purgeNow(memberId);
        cleanup.deleteNow(recorded.profileImageKey());
        subscriptions.deleteBillingKeysNow(memberId);
        // 인증 사진은 기록만 했고 저장소 삭제는 스케줄러가 한다(사진이 많아도 탈퇴 요청이 저장소를 하나씩 기다리지 않는다).
    }

    /**
     * 한 시도가 즉시 삭제를 시도할 객체(프로필 이미지 1장). 커밋 뒤에만 지운다. 인증 사진은 기록만 한다.
     *
     * @param profileImageKey 프로필 이미지 키. 없으면 {@code null}
     */
    private record Recorded(String profileImageKey) {}

    /** 한 시도. DB 쓰기만 한다(재시도되므로 외부 호출을 넣지 않는다). @return 즉시 삭제할 프로필 이미지 */
    private Recorded withdrawOnce(
            long memberId,
            OptionalInt verifiedAuthVersion,
            SocialProvider provider,
            String subject,
            ProviderTokenCustody custody,
            boolean recordRevocations) {
        ProfileImageLock member = profiles.lockProfileImage(memberId)
                .filter(ProfileImageLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        if (verifiedAuthVersion.isPresent() && passwords.lockAuthVersion(memberId) != verifiedAuthVersion.getAsInt()) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
        // 연결 행은 탈퇴(이 잠금 안)에서만 해제되므로 회원 행 잠금으로 직렬화된다.
        if (provider != null && passwords.countActiveSocialLink(memberId, provider.name(), subject) != 1) {
            throw new BusinessException(ErrorCode.REAUTH_TOKEN_INVALID);
        }
        if (recordRevocations) {
            // 해제하기 전에, 같은 잠금 안에서 지금 활성인 연결을 센다.
            recordRevocations(memberId, passwords.findActiveSocialLinks(memberId), provider, subject, custody);
        }
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        // 이미지 해제는 활성 회원에만 적용되므로 상태를 바꾸기 전에 한다.
        profiles.updateProfileImage(memberId, null, null, now);
        String recordedKey = cleanup.record(memberId, member.imageKey());
        profiles.markWithdrawn(memberId, now);
        profiles.unlinkSocialAccounts(memberId, now);
        sessionCleanup.record(memberId);
        likes.deleteAllByMember(memberId);
        follows.deleteAllByFollower(memberId);
        follows.deleteAllByFollowing(memberId);
        for (String photoKey : challengeParticipations.selectCheckinImageKeysByMember(memberId)) {
            challengeCleanup.recordCheckinPhoto(photoKey);
        }
        challengeParticipations.deleteCheckinsByMember(memberId);
        challengeParticipations.deleteByMember(memberId);
        subscriptions.record(memberId, now);
        return new Recorded(recordedKey);
    }

    /**
     * 활성 연결마다 outbox 한 행(SCRUM-27 §10.1). 증명의 제공자이면서 식별자가 정확히 같은 연결만, 암호문이 있으면 {@code PENDING}이다. 비밀번호 탈퇴·다른 제공자·암호문
     * 없는 증명은 {@code NEEDS_REAUTH}(제공자 호출 없음, 집계용)다. 탈퇴와 함께 커밋되거나 함께 사라지며, 교착 재시도는 앞 시도가 롤백된 뒤 처음부터 다시 기록한다.
     */
    private void recordRevocations(
            long memberId,
            List<ActiveSocialLink> links,
            SocialProvider provider,
            String subject,
            ProviderTokenCustody custody) {
        boolean proofLinkFound = false;
        for (ActiveSocialLink link : links) {
            SocialProvider linkProvider = SocialProvider.valueOf(link.provider());
            boolean proofLink = provider == linkProvider && link.subject().equals(subject);
            RecordResult result;
            if (proofLink && custody != null) {
                result = revocations.recordPending(
                        memberId, linkProvider, link.subject(), custody.ciphertext(), custody.tokenReceivedAt());
            } else {
                result = revocations.recordNeedsReauth(memberId, linkProvider, link.subject());
            }
            proofLinkFound |= proofLink;
            if (proofLink && result == RecordResult.SUBJECT_MISMATCH) {
                // 증명한 계정이 아닌 식별자로 이미 기록돼 있다. 다른 계정의 token·의무와 섞지 않고 탈퇴 전체를 되돌린다.
                throw new BusinessException(ErrorCode.REAUTH_TOKEN_INVALID);
            }
        }
        if (provider != null && !proofLinkFound) {
            // 잠금 안 재확인(countActiveSocialLink)을 통과했으므로 일어나지 않아야 한다. 맞는 연결 없이 기록하지 않는다.
            throw new BusinessException(ErrorCode.REAUTH_TOKEN_INVALID);
        }
    }
}
