package com.agrihungry.comment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.agrihungry.comment.mapper.CommentMapper;
import com.agrihungry.comment.mapper.CommentMapper.LiveComment;
import com.agrihungry.comment.mapper.CommentMapper.MemberLock;
import com.agrihungry.comment.repository.CommentReader;
import com.agrihungry.comment.repository.CommentReader.CommentRow;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.notification.service.NotificationWriter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** R-4 수정 규칙을 DB 없이 검증한다(변경 없음·수정 시각·권한·잠금 순서). DB 경계는 {@code CommentApiIntegrationTest}. */
class CommentServiceUpdateTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 1, 9, 0);

    private final CommentMapper comments = mock(CommentMapper.class);
    private final CommentReader reader = mock(CommentReader.class);
    private final NotificationWriter notifications = mock(NotificationWriter.class);

    private CommentService service(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(KST).toInstant(), KST);
        return new CommentService(comments, reader, notifications, clock);
    }

    private void stub(String role, long authorId, LocalDateTime updatedAt) {
        when(comments.lockMember(7L)).thenReturn(Optional.of(new MemberLock(role, "ACTIVE")));
        when(comments.lockLivePost(3L)).thenReturn(true);
        when(comments.lockLiveComment(3L, 5L))
                .thenReturn(Optional.of(new LiveComment(authorId, "본문", CREATED, updatedAt)));
        when(comments.selectMentionedMemberIds(5L)).thenReturn(List.of(8L, 9L));
        when(reader.find(5L))
                .thenReturn(
                        Optional.of(new CommentRow(5, authorId, "ACTIVE", "닉", null, "본문", false, CREATED, updatedAt)));
    }

    @Test
    @DisplayName("본문·언급이 그대로면 아무것도 쓰지 않고 알림도 없다")
    void noChange() {
        stub("USER", 7L, CREATED);
        when(comments.lockActiveMembers(List.of(8L, 9L))).thenReturn(List.of(8L, 9L));

        service(CREATED.plusDays(1)).update(7L, 3L, 5L, "본문", List.of(8L, 9L));

        verify(comments, never()).updateContent(anyLong(), any(), any());
        verify(comments, never()).deleteMentions(anyLong());
        verify(notifications, never()).commentEdited(anyLong(), anyLong(), anyLong(), any(), any());
    }

    @Test
    @DisplayName("변경은 잠금 순서(회원→게시글→댓글→언급 회원)로 읽고, 새 언급만 알림에 넘기며, 수정 시각은 createdAt보다 반드시 크다")
    void changeUsesLockOrderAndStrictlyLaterTime() {
        stub("USER", 7L, CREATED);
        when(comments.lockActiveMembers(List.of(9L, 10L))).thenReturn(List.of(9L, 10L));
        LocalDateTime clockBehind = CREATED.minusSeconds(5); // 시계가 작성 시각보다 이른 경우

        service(clockBehind).update(7L, 3L, 5L, "바뀜", List.of(9L, 10L));

        InOrder order = inOrder(comments);
        order.verify(comments).lockMember(7L);
        order.verify(comments).lockLivePost(3L);
        order.verify(comments).lockLiveComment(3L, 5L);
        order.verify(comments).lockActiveMembers(List.of(9L, 10L));
        LocalDateTime edited = CREATED.plus(1, ChronoUnit.MICROS);
        verify(comments).updateContent(5L, "바뀜", edited);
        verify(comments).deleteMentions(5L);
        verify(comments).insertMentions(5L, List.of(9L, 10L), edited);
        verify(notifications).commentEdited(7L, 3L, 5L, List.of(10L), edited);
    }

    @Test
    @DisplayName("작성자가 아니면 ADMIN이어도 403이고 언급 회원을 잠그지 않는다")
    void adminCannotEdit() {
        stub("ADMIN", 99L, CREATED);

        assertThatThrownBy(() -> service(CREATED.plusDays(1)).update(7L, 3L, 5L, "수정", List.of(8L)))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.AUTH_FORBIDDEN));
        verify(comments, never()).lockActiveMembers(any());
        verify(comments, never()).updateContent(anyLong(), any(), any());
    }
}
