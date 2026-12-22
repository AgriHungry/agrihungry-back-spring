package com.agrihungry.comment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
        verify(comments, never()).deleteMention(anyLong(), anyLong());
        verify(comments, never()).insertMentions(anyLong(), any(), any());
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
        verify(comments).deleteMention(5L, 8L);
        verify(comments).deleteMention(5L, 9L);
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

    @Test
    @DisplayName("언급 반영은 앞쪽이 같은 만큼 남기고 뒤쪽만 유일 키로 지운 뒤 나머지를 이어 넣는다(요청 순서 유지)")
    void mentionsKeepCommonPrefix() {
        stub("USER", 7L, CREATED);
        when(comments.lockActiveMembers(List.of(8L, 10L, 11L))).thenReturn(List.of(8L, 10L, 11L));

        service(CREATED.plusDays(1)).update(7L, 3L, 5L, "본문", List.of(8L, 10L, 11L));

        verify(comments).deleteMention(5L, 9L);
        verify(comments, never()).deleteMention(5L, 8L);
        verify(comments).insertMentions(eq(5L), eq(List.of(10L, 11L)), any());
    }

    @Test
    @DisplayName("이전 언급이 없으면 삭제를 부르지 않는다(갭 잠금 교착 방지)")
    void noPreviousMentionsNeverDeletes() {
        stub("USER", 7L, CREATED);
        when(comments.selectMentionedMemberIds(5L)).thenReturn(List.of());
        when(comments.lockActiveMembers(List.of(9L))).thenReturn(List.of(9L));

        service(CREATED.plusDays(1)).update(7L, 3L, 5L, "본문", List.of(9L));

        verify(comments, never()).deleteMention(anyLong(), anyLong());
        verify(comments).insertMentions(eq(5L), eq(List.of(9L)), any());
    }

    @Test
    @DisplayName("언급을 모두 빼면 이전 행만 유일 키로 지우고 삽입은 없다")
    void clearingMentionsOnlyDeletesExistingRows() {
        stub("USER", 7L, CREATED);

        service(CREATED.plusDays(1)).update(7L, 3L, 5L, "본문", List.of());

        verify(comments).deleteMention(5L, 8L);
        verify(comments).deleteMention(5L, 9L);
        verify(comments, never()).insertMentions(anyLong(), any(), any());
    }
}
