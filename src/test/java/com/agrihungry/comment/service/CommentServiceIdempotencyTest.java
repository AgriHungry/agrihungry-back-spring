package com.agrihungry.comment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.agrihungry.comment.dto.CommentResponse;
import com.agrihungry.comment.mapper.CommentMapper;
import com.agrihungry.comment.mapper.CommentMapper.KeyedComment;
import com.agrihungry.comment.mapper.CommentMapper.MemberLock;
import com.agrihungry.comment.repository.CommentReader;
import com.agrihungry.comment.repository.CommentReader.CommentRow;
import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.notification.service.NotificationWriter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CommentServiceIdempotencyTest {

    private static final LocalDateTime CREATED = LocalDateTime.of(2026, 12, 1, 9, 0);

    private final CommentMapper comments = mock(CommentMapper.class);
    private final CommentReader reader = mock(CommentReader.class);
    private final NotificationWriter notifications = mock(NotificationWriter.class);
    private final CommentService service = new CommentService(comments, reader, notifications, Clock.systemUTC());

    @BeforeEach
    void stub() {
        when(comments.lockMember(7L)).thenReturn(Optional.of(new MemberLock("USER", "ACTIVE")));
        when(comments.lockLivePost(3L)).thenReturn(true);
    }

    private CommentResponse create() {
        return service.create(7L, 3L, "다시 보낸 본문", List.of(8L), "k");
    }

    private void existing(long postId, boolean deleted) {
        when(comments.selectByIdempotencyKey(7L, "k")).thenReturn(Optional.of(new KeyedComment(5L, postId, deleted)));
    }

    @Test
    @DisplayName("이미 쓴 키면 언급 검사·INSERT·알림 없이 처음 댓글을 돌려준다")
    void replays() {
        existing(3L, false);
        when(reader.find(5L))
                .thenReturn(Optional.of(new CommentRow(5, 7, "ACTIVE", "닉", null, "처음 본문", false, CREATED, CREATED)));

        CommentResponse result = create();

        assertThat(result.commentId()).isEqualTo(5L);
        assertThat(result.content()).isEqualTo("처음 본문");
        verify(comments).selectByIdempotencyKey(7L, "k");
        verifyNoInteractions(notifications);
    }

    @Test
    @DisplayName("처음 댓글이 삭제됐으면 COMMENT_NOT_FOUND")
    void deleted() {
        existing(3L, true);

        assertThatThrownBy(this::create)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COMMENT_NOT_FOUND));
        verifyNoInteractions(notifications, reader);
    }

    @Test
    @DisplayName("다른 게시글의 댓글에 쓴 키면 INVALID_INPUT(삭제 여부와 무관)")
    void otherPost() {
        existing(4L, true);

        assertThatThrownBy(this::create).isInstanceOf(InvalidRequestException.class);
        verifyNoInteractions(notifications, reader);
    }
}
