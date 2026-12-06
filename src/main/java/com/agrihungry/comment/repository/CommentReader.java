package com.agrihungry.comment.repository;

import com.agrihungry.comment.mapper.CommentMapper;
import com.agrihungry.comment.mapper.CommentMapper.RawCommentRow;
import com.agrihungry.image.ProfileImageUrls;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 작성자 이미지 URL이 필요한 댓글 조회(목록·단건). SQL은 {@link CommentMapper}에 있고 여기서는 원본 열 행을 응답용 행으로 바꾸기만 한다(URL 계산에 스프링 빈
 * {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2장 예외). SQL이나 조건 로직을 더하지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class CommentReader {

    private final CommentMapper comments;
    private final ProfileImageUrls profileImages;

    /** 작성자 정보는 탈퇴 여부를 판단할 수 있도록 상태와 함께 읽는다. */
    public record CommentRow(
            long id,
            long memberId,
            String memberStatus,
            String nickname,
            String profileImageUrl,
            String content,
            boolean deleted,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /** 오래된순({@code created_at ASC, id ASC}). */
    public List<CommentRow> page(long postId, int limit, long offset) {
        return comments.selectPage(postId, limit, offset).stream()
                .map(this::commentRow)
                .toList();
    }

    public Optional<CommentRow> find(long commentId) {
        return comments.selectById(commentId).map(this::commentRow);
    }

    private CommentRow commentRow(RawCommentRow row) {
        return new CommentRow(
                row.id(),
                row.memberId(),
                row.memberStatus(),
                row.nickname(),
                profileImages.read(row.memberId(), row.profileImageKey(), row.profileImageUrl()),
                row.content(),
                row.deleted(),
                row.createdAt(),
                row.updatedAt());
    }
}
