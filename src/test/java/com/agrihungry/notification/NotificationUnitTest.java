package com.agrihungry.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.notification.controller.NotificationController;
import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.notification.mapper.NotificationMapper;
import com.agrihungry.notification.mapper.NotificationMapper.NewNotification;
import com.agrihungry.notification.repository.NotificationReader;
import com.agrihungry.notification.repository.NotificationReader.NotificationRow;
import com.agrihungry.notification.service.NotificationService;
import com.agrihungry.notification.service.NotificationWriter;
import com.agrihungry.notification.stream.NotificationsRead;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * DB 없이 검증하는 알림 규칙: 수신자 결정·중복 병합, 응답 형태(JSON), 삭제 대상 target:null, N-4 기준 시각, N-3 본문 검증. DB 경계는 {@link
 * NotificationApiIntegrationTest}·{@link NotificationApprovedPolicyIntegrationTest}.
 */
class NotificationUnitTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 15, 0);

    private final NotificationMapper repository = mock(NotificationMapper.class);
    private final NotificationWriter writer = new NotificationWriter(repository, event -> {});
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @DisplayName("댓글 수정: 새 언급에만 MENTION, 수정자·글 작성자·이미 알림을 받은 회원은 제외하고, 추가된 언급이 없으면 아무것도 저장하지 않는다")
    void commentEdited_onlyNewMentions() {
        when(repository.commentNotificationRecipientIds(101L)).thenReturn(List.of(9L, 4L));
        when(repository.activePostAuthorId(10L)).thenReturn(Optional.of(3L));

        writer.commentEdited(1L, 10L, 101L, List.of(1L, 2L, 3L, 4L, 5L, 2L), NOW);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<NewNotification>> saved = ArgumentCaptor.forClass(Collection.class);
        verify(repository).insertAll(saved.capture(), eq(NOW));
        assertThat(saved.getValue())
                .containsExactly(
                        new NewNotification(2L, 1L, NotificationType.MENTION, 101L, 10L, 101L),
                        new NewNotification(5L, 1L, NotificationType.MENTION, 101L, 10L, 101L));

        NotificationMapper none = mock(NotificationMapper.class);
        new NotificationWriter(none, event -> {}).commentEdited(1L, 10L, 101L, List.of(), NOW);
        verifyNoInteractions(none);
    }

    @Test
    @DisplayName("댓글: 작성자가 언급되면 MENTION 한 건, 다른 언급 회원은 MENTION, 자기 자신은 제외")
    void comment_mentionWinsOverComment() {
        when(repository.activePostAuthorId(10L)).thenReturn(Optional.of(1L));
        writer.commentCreated(2L, 10L, 100L, List.of(3L, 1L, 2L), NOW);

        assertThat(captured())
                .containsExactly(
                        new NewNotification(3L, 2L, NotificationType.MENTION, 100L, 10L, 100L),
                        new NewNotification(1L, 2L, NotificationType.MENTION, 100L, 10L, 100L));
    }

    @Test
    @DisplayName("댓글: 언급이 없으면 게시글 작성자에게 COMMENT, 내 글에 내가 쓴 댓글·탈퇴 작성자는 없음")
    void comment_authorOnly() {
        when(repository.activePostAuthorId(10L)).thenReturn(Optional.of(1L));
        writer.commentCreated(2L, 10L, 100L, List.of(), NOW);
        assertThat(captured()).containsExactly(new NewNotification(1L, 2L, NotificationType.COMMENT, 100L, 10L, 100L));

        NotificationMapper own = mock(NotificationMapper.class);
        when(own.activePostAuthorId(10L)).thenReturn(Optional.of(1L));
        new NotificationWriter(own, event -> {}).commentCreated(1L, 10L, 101L, List.of(1L), NOW);
        assertThat(captured(own)).isEmpty();

        NotificationMapper gone = mock(NotificationMapper.class);
        when(gone.activePostAuthorId(10L)).thenReturn(Optional.empty());
        new NotificationWriter(gone, event -> {}).commentCreated(2L, 10L, 102L, List.of(), NOW);
        assertThat(captured(gone)).isEmpty();
    }

    @Test
    @DisplayName("게시글: 활성 팔로워 각각에게 FOLLOWING_POST, 팔로우: 대상에게 FOLLOW, 자기 자신은 없음")
    void postAndFollow() {
        when(repository.activeFollowerIds(1L)).thenReturn(List.of(2L, 3L));
        writer.postCreated(1L, 50L, NOW);
        assertThat(captured())
                .containsExactly(
                        new NewNotification(2L, 1L, NotificationType.FOLLOWING_POST, 50L, 50L, null),
                        new NewNotification(3L, 1L, NotificationType.FOLLOWING_POST, 50L, 50L, null));

        NotificationMapper follow = mock(NotificationMapper.class);
        new NotificationWriter(follow, event -> {}).followed(1L, 2L, 7L, NOW);
        assertThat(captured(follow))
                .containsExactly(new NewNotification(2L, 1L, NotificationType.FOLLOW, 7L, null, null));

        NotificationMapper self = mock(NotificationMapper.class);
        new NotificationWriter(self, event -> {}).followed(1L, 1L, 7L, NOW);
        verifyNoInteractions(self);
    }

    @Test
    @DisplayName("종류별 중복 판정 원천: 댓글·언급은 같은 원천(COMMENT)")
    void sourceTypes() {
        assertThat(NotificationType.FOLLOW.sourceType()).isEqualTo("FOLLOW");
        assertThat(NotificationType.FOLLOWING_POST.sourceType()).isEqualTo("POST");
        assertThat(NotificationType.COMMENT.sourceType()).isEqualTo(NotificationType.MENTION.sourceType());
    }

    @Test
    @DisplayName("응답 JSON: API v2 §6 예시의 필드와 종류별 target 형태, 탈퇴 actor 가림")
    void responseJson() throws Exception {
        Map<String, Object> mention = toJson(new NotificationRow(
                900L, NotificationType.MENTION, 5L, "ACTIVE", "초보농부", null, 101L, 501L, true, true, null, NOW));
        assertThat(mention)
                .containsOnlyKeys("notificationId", "type", "actor", "target", "message", "read", "createdAt");
        assertThat(mention.get("notificationId")).isEqualTo(900);
        assertThat(mention.get("type")).isEqualTo("MENTION");
        assertThat(mention.get("actor")).isEqualTo(actor(5, "초보농부", false));
        assertThat(mention.get("target"))
                .isEqualTo(Map.of("type", "POST", "postId", 101, "commentId", 501, "commentDeleted", false));
        assertThat(mention.get("message")).isEqualTo("초보농부님이 댓글에서 회원님을 언급했어요.");
        assertThat(mention.get("read")).isEqualTo(false);
        assertThat(mention.get("createdAt")).isEqualTo("2026-12-01T15:00:00+09:00");

        Map<String, Object> post = toJson(new NotificationRow(
                1L, NotificationType.FOLLOWING_POST, 5L, "ACTIVE", "초보농부", "u", 101L, null, true, false, NOW, NOW));
        assertThat(post.get("target")).isEqualTo(Map.of("type", "POST", "postId", 101));
        assertThat(post.get("read")).isEqualTo(true);

        Map<String, Object> follow = toJson(new NotificationRow(
                2L, NotificationType.FOLLOW, 5L, "WITHDRAWN", "옛닉네임", "u", null, null, false, false, null, NOW));
        assertThat(follow.get("actor")).isEqualTo(actor(null, "탈퇴한 회원", true));
        Map<String, Object> memberTarget = new HashMap<>();
        memberTarget.put("type", "MEMBER");
        memberTarget.put("memberId", null);
        assertThat(follow.get("target")).isEqualTo(memberTarget);
        assertThat(follow.get("message")).isEqualTo("탈퇴한 회원님이 회원님을 팔로우했어요.");
    }

    @Test
    @DisplayName(
            "삭제 대상(2026-12-17 결정): 글이 삭제되면 target null, 댓글만 삭제되면 글 target+commentDeleted(commentId null), 살아 있으면 그대로")
    void deletedTarget_nullTargetMatrix() throws Exception {
        record Case(
                NotificationType type,
                Long postId,
                Long commentId,
                boolean postLive,
                boolean commentLive,
                Object expected) {}
        Map<String, Object> livePost = Map.of("type", "POST", "postId", 101);
        Map<String, Object> liveComment =
                Map.of("type", "POST", "postId", 101, "commentId", 501, "commentDeleted", false);
        // 삭제된 댓글의 id는 숫자로 내리지 않는다(키는 있고 값은 null).
        Map<String, Object> deletedComment = new HashMap<>();
        deletedComment.put("type", "POST");
        deletedComment.put("postId", 101);
        deletedComment.put("commentId", null);
        deletedComment.put("commentDeleted", true);
        Map<String, Object> liveMember = Map.of("type", "MEMBER", "memberId", 5);
        List<Case> cases = List.of(
                new Case(NotificationType.FOLLOWING_POST, 101L, null, true, false, livePost),
                new Case(NotificationType.FOLLOWING_POST, 101L, null, false, false, null),
                new Case(NotificationType.COMMENT, 101L, 501L, true, true, liveComment),
                new Case(NotificationType.COMMENT, 101L, 501L, true, false, deletedComment),
                new Case(NotificationType.COMMENT, 101L, 501L, false, true, null),
                new Case(NotificationType.COMMENT, 101L, 501L, false, false, null),
                new Case(NotificationType.MENTION, 101L, 501L, true, true, liveComment),
                new Case(NotificationType.MENTION, 101L, 501L, true, false, deletedComment),
                new Case(NotificationType.MENTION, 101L, 501L, false, true, null),
                new Case(NotificationType.MENTION, 101L, 501L, false, false, null),
                // FOLLOW는 게시글·댓글 대상이 아니다. 조인 결과(false)와 무관하게 MEMBER target을 유지한다.
                new Case(NotificationType.FOLLOW, null, null, false, false, liveMember));
        for (Case c : cases) {
            Map<String, Object> body = toJson(new NotificationRow(
                    1L,
                    c.type(),
                    5L,
                    "ACTIVE",
                    "초보농부",
                    null,
                    c.postId(),
                    c.commentId(),
                    c.postLive(),
                    c.commentLive(),
                    null,
                    NOW));
            assertThat(body).as("%s", c).containsKey("target");
            assertThat(body.get("target")).as("%s", c).isEqualTo(c.expected());
            // 알림 자체(종류·actor·문구·읽음)는 그대로다.
            assertThat(body.get("type")).isEqualTo(c.type().name());
            assertThat(body.get("actor")).isEqualTo(actor(5, "초보농부", false));
            assertThat(body.get("read")).isEqualTo(false);
        }

        // 탈퇴 actor + 삭제된 대상: actor는 가리고 target은 null.
        Map<String, Object> withdrawnDeleted = toJson(new NotificationRow(
                3L, NotificationType.MENTION, 5L, "WITHDRAWN", "옛닉네임", "u", 101L, 501L, false, false, null, NOW));
        assertThat(withdrawnDeleted.get("actor")).isEqualTo(actor(null, "탈퇴한 회원", true));
        assertThat(withdrawnDeleted).containsEntry("target", null);
    }

    @Test
    @DisplayName("N-4 기준 시각: 트랜잭션·연결보다 먼저 서버 시계로 한 번 잡아 그 값으로만 처리한다(클라이언트 값 없음)")
    void markAllRead_usesServerReferenceTimeOnce() throws Exception {
        java.time.Instant instant = java.time.Instant.parse("2026-12-04T06:00:00.123456789Z");
        NotificationMapper repo = mock(NotificationMapper.class);
        NotificationService service = new NotificationService(
                repo,
                mock(NotificationReader.class),
                java.time.Clock.fixed(instant, com.agrihungry.global.config.ClockConfig.KST),
                event -> {});
        service.markAllRead(7L);
        // KST 15:00:00.123456 — DATETIME(6)에 맞춰 마이크로초로 자른 값.
        verify(repo).markAllRead(7L, LocalDateTime.of(2026, 12, 4, 15, 0, 0, 123_456_000));
        // 메서드에 트랜잭션이 없어야 연결 대기 전에 기준 시각이 잡힌다.
        assertThat(NotificationService.class
                        .getMethod("markAllRead", long.class)
                        .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class))
                .isFalse();
        assertThat(NotificationService.class.isAnnotationPresent(
                        org.springframework.transaction.annotation.Transactional.class))
                .isFalse();
    }

    @Test
    @DisplayName("읽음 신호: N-3·N-4가 실제로 바꾼 회원만 알리고, 변경 0건·없는 알림은 알리지 않는다")
    void readPublishesOnlyWhenChanged() {
        NotificationMapper repo = mock(NotificationMapper.class);
        List<Object> published = new ArrayList<>();
        NotificationReader reader = mock(NotificationReader.class);
        NotificationService service =
                new NotificationService(repo, reader, java.time.Clock.systemUTC(), published::add);
        NotificationRow row = new NotificationRow(
                5L, NotificationType.FOLLOW, 2L, "ACTIVE", "초보농부", null, null, null, false, false, NOW, NOW);
        when(reader.findOwned(7L, 5L)).thenReturn(Optional.of(row));

        // 이미 읽은 알림의 반복, 바꿀 것이 없는 N-4.
        service.markRead(7L, 5L);
        service.markAllRead(7L);
        // 없는·타인 알림은 404.
        assertThatThrownBy(() -> service.markRead(7L, 6L)).isInstanceOf(BusinessException.class);
        assertThat(published).isEmpty();

        when(repo.markRead(eq(7L), eq(5L), any())).thenReturn(1);
        service.markRead(7L, 5L);
        assertThat(published).containsExactly(new NotificationsRead(7L));

        published.clear();
        when(repo.markAllRead(eq(8L), any())).thenReturn(3);
        service.markAllRead(8L);
        assertThat(published).containsExactly(new NotificationsRead(8L));
    }

    @Test
    @DisplayName("N-3 본문: read는 정확히 true만 허용")
    void markReadBody() {
        NotificationController.requireReadTrue(Map.of("read", true));
        Map<String, Object> nullRead = new HashMap<>();
        nullRead.put("read", null);
        for (Map<String, Object> bad : List.of(
                Map.<String, Object>of("read", false),
                Map.<String, Object>of("read", "true"),
                Map.<String, Object>of("read", 1),
                Map.<String, Object>of(),
                nullRead)) {
            assertThatThrownBy(() -> NotificationController.requireReadTrue(bad))
                    .isInstanceOf(InvalidRequestException.class)
                    .satisfies(e -> assertThat(((InvalidRequestException) e)
                                    .getErrors()
                                    .get(0)
                                    .field())
                            .isEqualTo("read"));
        }
    }

    private Map<String, Object> toJson(NotificationRow row) throws Exception {
        String body = json.writeValueAsString(NotificationService.toResponse(row));
        return json.readValue(body, new TypeReference<>() {});
    }

    private static Map<String, Object> actor(Integer memberId, String nickname, boolean withdrawn) {
        Map<String, Object> actor = new HashMap<>();
        actor.put("memberId", memberId);
        actor.put("nickname", nickname);
        actor.put("profileImageUrl", null);
        actor.put("withdrawn", withdrawn);
        return actor;
    }

    private List<NewNotification> captured() {
        return captured(repository);
    }

    @SuppressWarnings("unchecked")
    private static List<NewNotification> captured(NotificationMapper repo) {
        ArgumentCaptor<Collection<NewNotification>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(repo).insertAll(captor.capture(), eq(NOW));
        return new ArrayList<>(captor.getValue());
    }
}
