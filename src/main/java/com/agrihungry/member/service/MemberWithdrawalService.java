package com.agrihungry.member.service;

import com.agrihungry.auth.session.WithdrawnSessionCleanup;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.transaction.DeadlockRetryTransaction;
import com.agrihungry.member.domain.SocialProvider;
import com.agrihungry.member.mapper.FollowMapper;
import com.agrihungry.member.mapper.MemberPasswordMapper;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.ProfileImageLock;
import com.agrihungry.post.mapper.PostLikeMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.OptionalInt;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 탈퇴의 DB 트랜잭션(W13, SCRUM-27). 제공자와 무관한 내부 서비스다.
 *
 * <p><b>호출 전제:</b> 호출자가 본인 재인증(비밀번호 또는 일회용 {@code reauthToken})과 동의를 이미 확인했어야 한다. 이 서비스는 증명을 대조하지 않는다. 비밀번호로 재인증한
 * 호출자(M-6)는 {@link #withdraw(long, int)}로 대조한 {@code auth_version}을 넘겨 잠금 안에서 다시 확인받는다. 제공자 연결 폐기와 그 재시도 기록, SSE 연결의 즉시 종료는 여기에
 * 없다(docs/db/member-auth.md의 ‘탈퇴 DB 트랜잭션’).
 *
 * <h2>한 트랜잭션</h2>
 *
 * <ol>
 *   <li>회원 행 {@code FOR UPDATE} → 활성 확인(아니면 401 {@code AUTH_UNAUTHORIZED}). 관계를 지우기 전에 잠가야 진행 중인 팔로우·좋아요·게시글·프로필 쓰기와
 *       직렬화된다(docs/db/follow.md §7.4). 같은 회원의 중복·동시 탈퇴는 여기서 하나만 통과한다.
 *   <li>프로필 이미지 키·URL 해제와 이전 객체 삭제 기록({@link ProfileImageCleanup#record}).
 *   <li>{@code WITHDRAWN} 전환(활성 이메일·닉네임 유일성 해제)과 소셜 연결 해제.
 *   <li>Redis 세션 정리 의도 기록({@link WithdrawnSessionCleanup#record}).
 *   <li>이 회원이 누른 좋아요와 양방향 팔로우 관계 hard delete. 작성한 게시글·댓글은 건드리지 않는다.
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
    private final WithdrawnSessionCleanup sessionCleanup;
    private final DeadlockRetryTransaction tx;
    private final Clock clock;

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
        run(memberId, OptionalInt.of(verifiedAuthVersion), provider, subject);
    }

    private void run(long memberId, OptionalInt verifiedAuthVersion) {
        run(memberId, verifiedAuthVersion, null, null);
    }

    private void run(long memberId, OptionalInt verifiedAuthVersion, SocialProvider provider, String subject) {
        String recordedKey =
                tx.execute("member-withdrawal", () -> withdrawOnce(memberId, verifiedAuthVersion, provider, subject));
        sessionCleanup.purgeNow(memberId);
        cleanup.deleteNow(recordedKey);
    }

    /** 한 시도. DB 쓰기만 한다(재시도되므로 외부 호출을 넣지 않는다). @return 삭제를 기록한 이미지 키, 없으면 {@code null} */
    private String withdrawOnce(
            long memberId, OptionalInt verifiedAuthVersion, SocialProvider provider, String subject) {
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
        return recordedKey;
    }
}
