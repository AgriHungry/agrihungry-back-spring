package com.agrihungry.member.service;

import com.agrihungry.global.config.ClockConfig;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.response.PageParams;
import com.agrihungry.global.response.PageResponse;
import com.agrihungry.member.dto.ProfileResponses.MyProfile;
import com.agrihungry.member.dto.ProfileResponses.PublicProfile;
import com.agrihungry.member.mapper.ProfileMapper;
import com.agrihungry.member.mapper.ProfileMapper.MemberLock;
import com.agrihungry.member.repository.ProfileReader;
import com.agrihungry.member.repository.ProfileReader.ProfileRow;
import com.agrihungry.post.dto.PostResponses.PostSummary;
import com.agrihungry.post.service.PostQueryService;
import com.agrihungry.subscription.service.SubscriptionBenefits;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.LongFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 프로필·내 글·좋아요한 글(M-1·M-2·M-7~M-9).
 *
 * <ul>
 *   <li>탈퇴(비활성) 회원의 공개 프로필(M-7)과 작성 글 목록(M-8)은 404 {@code MEMBER_NOT_FOUND}다(API v2 탈퇴 처리). 본인 경로에서 회원이 이미 비활성이면 세션이 더
 *       유효하지 않은 것으로 보고 401이다(팔로우·게시글 쓰기와 같은 규칙).
 *   <li>목록의 요약·작성자 표시·카운트는 P-1과 같은 매핑({@link PostQueryService#summariesInOrder})을 쓴다.
 *   <li>각 조회는 읽기 전용 트랜잭션 하나에서 실행한다. MySQL 기본 격리(REPEATABLE READ)에서 건수와 페이지 ID를 같은 스냅샷으로 읽는다.
 * </ul>
 *
 * <h2>M-2 수정</h2>
 *
 * 회원 행을 {@code FOR UPDATE}로 잠근 뒤 활성 상태를 확인하고 쓴다. 탈퇴 트랜잭션도 회원 행을 배타 잠금하므로 한쪽이 먼저 끝나며, 탈퇴가 먼저 커밋하면 수정은 401이다.
 * 닉네임은 가입(A-2/A-3)과 같은 규칙이다. 자기소개는 15 D13대로 최대 255 코드포인트이고 NUL·짝 없는 서로게이트를 거부하며, 명시적 {@code null}은 지우기,
 * 생략은 유지다(본문 해석은 {@code ProfileRequestParser}).
 */
@Service
@RequiredArgsConstructor
public class ProfileService {

    private final ProfileMapper profiles;
    private final ProfileReader reader;
    private final PostQueryService postQueries;
    private final LikedPostsAccessPolicy likedPostsAccess;
    private final Clock clock;
    private final SubscriptionBenefits benefits;

    // ---------------------------------------------------------------- M-1·M-7

    @Transactional(readOnly = true)
    public MyProfile myProfile(long memberId) {
        ProfileRow row = reader.profile(memberId, null)
                .filter(ProfileRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        return new MyProfile(
                row.memberId(),
                row.nickname(),
                row.bio(),
                row.profileImageUrl(),
                row.postCount(),
                row.receivedLikeCount(),
                row.followingCount(),
                row.followerCount(),
                row.email(),
                profiles.linkedProviders(memberId),
                row.hasPassword(),
                row.role(),
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                        row.createdAt().atZone(ClockConfig.KST).toOffsetDateTime()),
                benefits.tierOf(memberId).name());
    }

    @Transactional(readOnly = true)
    public PublicProfile publicProfile(long memberId, Long viewerId) {
        ProfileRow row = reader.profile(memberId, viewerId)
                .filter(ProfileRow::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));
        boolean me = viewerId != null && viewerId == memberId;
        return new PublicProfile(
                row.memberId(),
                row.nickname(),
                row.bio(),
                row.profileImageUrl(),
                row.postCount(),
                row.receivedLikeCount(),
                row.followingCount(),
                row.followerCount(),
                DateTimeFormatter.ISO_LOCAL_DATE.format(row.createdAt()),
                me,
                viewerId != null && !me && row.viewerFollows());
    }

    // ---------------------------------------------------------------- M-2

    /** 생략한 값은 유지한다. 바뀐 값이 없어도 활성 확인 후 현재 프로필을 돌려준다. */
    @Transactional
    public MyProfile update(long memberId, ProfileUpdate update) {
        MemberLock lock = profiles.lockForUpdate(memberId)
                .filter(MemberLock::active)
                .orElseThrow(() -> new BusinessException(ErrorCode.AUTH_UNAUTHORIZED));
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (update.nickname() != null && !update.nickname().equals(lock.nickname())) {
            if (profiles.nicknameTakenByOther(update.nickname(), memberId)) {
                throw new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
            }
            try {
                profiles.updateNickname(memberId, update.nickname(), now);
            } catch (DuplicateKeyException e) {
                // 사전 확인 이후 다른 회원이 같은 닉네임으로 먼저 커밋(가입·수정)한 경우.
                throw new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
            }
        }
        if (update.bioPresent()) {
            profiles.updateBio(memberId, update.bio(), now);
        }
        return myProfile(memberId);
    }

    /**
     * @param nickname 생략이면 {@code null}
     * @param bioPresent 요청에 {@code bio} 키가 있었는지. {@code bio}가 {@code null}이면 지우기
     */
    public record ProfileUpdate(String nickname, boolean bioPresent, String bio) {}

    // ---------------------------------------------------------------- M-8·M-9

    @Transactional(readOnly = true)
    public PageResponse<PostSummary> memberPosts(long memberId, PageParams page) {
        if (!profiles.isActive(memberId)) {
            throw new BusinessException(ErrorCode.MEMBER_NOT_FOUND);
        }
        return page(profiles.countPosts(memberId), page, offset -> profiles.postIds(memberId, page.size(), offset));
    }

    /** M-9. 목록 조회와 공개 권한 검사를 분리한다. 현재 공개 경로는 {@code /members/me/liked-posts}뿐이라 항상 본인이다. */
    @Transactional(readOnly = true)
    public PageResponse<PostSummary> likedPosts(long ownerId, Long viewerId, PageParams page) {
        likedPostsAccess.check(viewerId, ownerId);
        return page(
                profiles.countLikedPosts(ownerId), page, offset -> profiles.likedPostIds(ownerId, page.size(), offset));
    }

    private PageResponse<PostSummary> page(long total, PageParams page, LongFunction<List<Long>> ids) {
        long offset = (long) (page.page() - 1) * page.size();
        List<PostSummary> content = offset < total ? postQueries.summariesInOrder(ids.apply(offset)) : List.of();
        return PageResponse.from(new PageImpl<>(content, PageRequest.of(page.page() - 1, page.size()), total));
    }
}
