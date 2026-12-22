package com.agrihungry.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import com.agrihungry.member.service.ProfileService.ProfileUpdate;
import com.agrihungry.post.dto.PostResponses.PostSummary;
import com.agrihungry.post.service.PostQueryService;
import com.agrihungry.subscription.domain.MembershipTier;
import com.agrihungry.subscription.service.SubscriptionBenefits;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * SCRUM-36 인수 검토(M-1·M-2·M-7~M-9)의 Docker 없는 서비스 단위 검증. Testcontainers 통합 테스트({@code ProfileApiIntegrationTest})는 로컬에서
 * Docker가 없으면 건너뛰므로, 서비스가 저장소 결과를 응답으로 옮기는 규칙만 여기서 고정한다.
 *
 * <ul>
 *   <li>본인 응답과 공개 응답의 필드 집합(직렬화 키)이 API v2 §2와 같고, 공개 응답에 이메일·소셜·권한·비밀번호 여부가 없다
 *   <li>두 응답의 네 통계가 같은 저장소 행에서 그대로 옮겨진다(D32)
 *   <li>{@code isFollowing}은 게스트·본인에게 false, {@code isMe}는 조회자가 같은 회원일 때만 true
 *   <li>가입 시각은 본인 응답에서 오프셋 포함 KST, 공개 응답에서 KST 날짜
 *   <li>M-9 권한 검사가 목록 조회보다 먼저이며, 거부 시 저장소를 읽지 않는다
 *   <li>탈퇴(비활성) 회원: 공개 경로 404, 본인 경로 401
 * </ul>
 *
 * 실제 SQL·집계·잠금은 검증하지 않는다(통합 테스트 소관). 자기소개 문자·길이(D13)는 {@code ProfileRequestParserTest}가 고정한다.
 */
class ProfileServiceAcceptanceTest {

    private static final long OWNER = 7;
    private static final long VIEWER = 11;
    private static final Instant NOW = Instant.parse("2026-12-02T03:04:05Z");
    /** KST 2026-11-21 00:30 = UTC 2026-11-20 15:30. KST 날짜와 UTC 날짜가 달라야 시간대 오류를 잡는다. */
    private static final LocalDateTime JOINED_KST = LocalDateTime.of(2026, 11, 21, 0, 30);

    private final ProfileMapper repo = mock(ProfileMapper.class);
    private final ProfileReader reader = mock(ProfileReader.class);
    private final PostQueryService postQueries = mock(PostQueryService.class);
    private final LikedPostsAccessPolicy policy = new LikedPostsAccessPolicy();
    private final ProfileService service = new ProfileService(
            repo,
            reader,
            postQueries,
            policy,
            Clock.fixed(NOW, ClockConfig.KST),
            mock(SubscriptionBenefits.class, call -> MembershipTier.FREE));
    private final JsonMapper json = JsonMapper.builder().build();

    // ---------------------------------------------------------------- 노출 필드

    @Test
    @DisplayName("공개 응답(M-7) 직렬화 키는 API v2 목록과 정확히 같고 이메일·소셜·권한·비밀번호 여부·가입 시각이 없다")
    void publicProfile_serializedKeysExactlyMatchSpec() {
        when(reader.profile(OWNER, null)).thenReturn(Optional.of(row("ACTIVE", false)));

        Map<String, Object> body = asMap(service.publicProfile(OWNER, null));

        assertThat(body)
                .containsOnlyKeys(
                        "memberId",
                        "nickname",
                        "bio",
                        "profileImageUrl",
                        "postCount",
                        "receivedLikeCount",
                        "followingCount",
                        "followerCount",
                        "joinedAt",
                        "isMe",
                        "isFollowing");
        assertThat(body.toString()).doesNotContain("owner@example.com");
        verify(repo, never()).linkedProviders(anyLong());
    }

    @Test
    @DisplayName("본인 응답(M-1) 직렬화 키는 API v2 예시와 정확히 같고 isMe·isFollowing·joinedAt이 없다")
    void myProfile_serializedKeysExactlyMatchSpec() {
        when(reader.profile(OWNER, null)).thenReturn(Optional.of(row("ACTIVE", false)));
        when(repo.linkedProviders(OWNER)).thenReturn(List.of("GOOGLE"));

        Map<String, Object> body = asMap(service.myProfile(OWNER));

        assertThat(body)
                .containsOnlyKeys(
                        "memberId",
                        "nickname",
                        "bio",
                        "profileImageUrl",
                        "postCount",
                        "receivedLikeCount",
                        "followingCount",
                        "followerCount",
                        "email",
                        "socialProviders",
                        "hasPassword",
                        "role",
                        "createdAt",
                        "tier");
        assertThat(body.get("tier")).isEqualTo("FREE");
        assertThat(body.get("email")).isEqualTo("owner@example.com");
        assertThat(body.get("socialProviders")).isEqualTo(List.of("GOOGLE"));
    }

    @Test
    @DisplayName("D32: M-1과 M-7은 같은 저장소 행의 네 통계를 그대로 옮긴다")
    void stats_identicalBetweenOwnerAndPublic() {
        when(reader.profile(eq(OWNER), any())).thenReturn(Optional.of(row("ACTIVE", false)));

        MyProfile mine = service.myProfile(OWNER);
        PublicProfile pub = service.publicProfile(OWNER, VIEWER);

        assertThat(List.of(mine.postCount(), mine.receivedLikeCount(), mine.followingCount(), mine.followerCount()))
                .containsExactly(3L, 5L, 2L, 4L)
                .containsExactly(pub.postCount(), pub.receivedLikeCount(), pub.followingCount(), pub.followerCount());
    }

    @Test
    @DisplayName("가입 시각: M-1 createdAt은 +09:00 오프셋, M-7 joinedAt은 KST 날짜(UTC 날짜가 아님)")
    void joinedDate_isKst() {
        when(reader.profile(eq(OWNER), any())).thenReturn(Optional.of(row("ACTIVE", false)));

        assertThat(service.myProfile(OWNER).createdAt()).isEqualTo("2026-11-21T00:30:00+09:00");
        assertThat(service.publicProfile(OWNER, null).joinedAt()).isEqualTo("2026-11-21");
    }

    // ---------------------------------------------------------------- 조회자 플래그

    @Test
    @DisplayName("isFollowing: 회원 조회자는 저장소 값, 게스트·본인은 저장소 값과 무관하게 false")
    void viewerFlags() {
        when(reader.profile(OWNER, VIEWER)).thenReturn(Optional.of(row("ACTIVE", true)));
        when(reader.profile(OWNER, null)).thenReturn(Optional.of(row("ACTIVE", true)));
        when(reader.profile(OWNER, OWNER)).thenReturn(Optional.of(row("ACTIVE", true)));

        PublicProfile member = service.publicProfile(OWNER, VIEWER);
        assertThat(member.me()).isFalse();
        assertThat(member.following()).isTrue();

        PublicProfile guest = service.publicProfile(OWNER, null);
        assertThat(guest.me()).isFalse();
        assertThat(guest.following()).isFalse();

        PublicProfile self = service.publicProfile(OWNER, OWNER);
        assertThat(self.me()).isTrue();
        assertThat(self.following()).isFalse();
    }

    // ---------------------------------------------------------------- 탈퇴·미존재

    @Test
    @DisplayName("탈퇴·미존재 회원: M-7·M-8은 404 MEMBER_NOT_FOUND이고 M-8은 글을 읽지 않는다")
    void inactiveOrMissing_publicPathsAreNotFound() {
        when(reader.profile(eq(OWNER), any())).thenReturn(Optional.of(row("WITHDRAWN", false)));
        when(reader.profile(eq(99L), any())).thenReturn(Optional.empty());
        when(repo.isActive(anyLong())).thenReturn(false);

        assertCode(() -> service.publicProfile(OWNER, VIEWER), ErrorCode.MEMBER_NOT_FOUND);
        assertCode(() -> service.publicProfile(99L, null), ErrorCode.MEMBER_NOT_FOUND);
        assertCode(() -> service.memberPosts(OWNER, new PageParams(1, 20)), ErrorCode.MEMBER_NOT_FOUND);
        verify(repo, never()).countPosts(anyLong());
        verify(repo, never()).postIds(anyLong(), anyInt(), anyLong());
        verifyNoInteractions(postQueries);
    }

    @Test
    @DisplayName("본인 경로: 비활성 회원의 M-1·M-2는 401이고 M-2는 닉네임·자기소개를 쓰지 않는다")
    void inactiveSelf_isUnauthorizedAndWritesNothing() {
        when(reader.profile(eq(OWNER), any())).thenReturn(Optional.of(row("WITHDRAWN", false)));
        when(repo.lockForUpdate(OWNER)).thenReturn(Optional.of(new MemberLock("WITHDRAWN", "owner1")));

        assertCode(() -> service.myProfile(OWNER), ErrorCode.AUTH_UNAUTHORIZED);
        assertCode(() -> service.update(OWNER, new ProfileUpdate("renamed", true, "bio")), ErrorCode.AUTH_UNAUTHORIZED);
        verify(repo, never()).updateNickname(anyLong(), anyString(), any());
        verify(repo, never()).updateBio(anyLong(), any(), any());
    }

    // ---------------------------------------------------------------- M-9 권한·페이지

    @Test
    @DisplayName("M-9: 본인이 아닌 조회자 403·게스트 401이며 거부 시 좋아요 목록을 읽지 않는다")
    void likedPosts_accessCheckedBeforeAnyRead() {
        assertCode(() -> service.likedPosts(OWNER, VIEWER, new PageParams(1, 20)), ErrorCode.AUTH_FORBIDDEN);
        assertCode(() -> service.likedPosts(OWNER, null, new PageParams(1, 20)), ErrorCode.AUTH_UNAUTHORIZED);
        verifyNoInteractions(repo, reader, postQueries);
    }

    @Test
    @DisplayName("M-9: 본인은 자기 ID로만 조회되고 offset은 (page-1)*size, 범위 밖 페이지는 ID를 읽지 않는다")
    void likedPosts_ownerPagesUseOwnId() {
        when(repo.countLikedPosts(OWNER)).thenReturn(5L);
        when(repo.likedPostIds(OWNER, 2, 2L)).thenReturn(List.of(30L, 20L));
        when(postQueries.summariesInOrder(List.of(30L, 20L))).thenReturn(List.of());

        PageResponse<PostSummary> page2 = service.likedPosts(OWNER, OWNER, new PageParams(2, 2));
        assertThat(page2.totalElements()).isEqualTo(5);
        assertThat(page2.totalPages()).isEqualTo(3);
        verify(repo).likedPostIds(OWNER, 2, 2L);

        PageResponse<PostSummary> beyond = service.likedPosts(OWNER, OWNER, new PageParams(4, 2));
        assertThat(beyond.content()).isEmpty();
        assertThat(beyond.totalElements()).isEqualTo(5);
        verify(repo, never()).likedPostIds(OWNER, 2, 6L);
        verify(repo, never()).countLikedPosts(VIEWER);
    }

    // ---------------------------------------------------------------- helpers

    private static ProfileRow row(String status, boolean viewerFollows) {
        return new ProfileRow(
                OWNER,
                "owner@example.com",
                "owner1",
                "소개",
                null,
                "USER",
                status,
                true,
                JOINED_KST,
                3,
                5,
                2,
                4,
                viewerFollows);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return json.convertValue(value, Map.class);
    }

    private static void assertCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
