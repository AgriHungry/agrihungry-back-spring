package com.agrihungry.comment.mapper;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 댓글·언급 SQL(W20). 스키마는 W15({@code V202612010910})의 {@code comment}·{@code comment_mention}을 그대로 쓴다. SQL은
 * {@code mapper/comment/CommentMapper.xml}.
 *
 * <p>잠금 조회는 서비스가 연 쓰기 트랜잭션 안에서만 호출한다. 잠금 순서는 작성 회원 → 게시글 → (R-3·R-4) 댓글 → (R-2·R-4) 언급 회원(ID 오름차순)이다. 게시글 삭제(P-6)도 회원 → 게시글
 * 순서로 잠그므로 교착 없이 직렬화된다.
 *
 * <p>댓글 목록·단건 조회는 작성자 이미지 URL을 만드는 데 스프링 빈이 필요해 {@link com.agrihungry.comment.repository.CommentReader}가 부른다
 * (docs/db/mybatis.md 2장).
 */
@Mapper
public interface CommentMapper {

    record MemberLock(String role, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    record LiveComment(long memberId, String content, LocalDateTime createdAt, LocalDateTime updatedAt) {}

    /** 같은 Idempotency-Key로 이미 만든 댓글. */
    record KeyedComment(long id, long postId, boolean deleted) {}

    record MentionRow(long commentId, long memberId, String memberStatus, String nickname) {}

    /** 댓글 한 건의 원본 열. {@code CommentReader} 밖에서 쓰지 않는다. */
    record RawCommentRow(
            long id,
            long memberId,
            String memberStatus,
            String nickname,
            String profileImageUrl,
            String profileImageKey,
            String content,
            boolean deleted,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    /** {@link #insertComment}의 파라미터. {@code useGeneratedKeys}가 {@code id}를 써 넣는다. */
    @Getter
    @RequiredArgsConstructor
    final class NewComment {
        private final long postId;
        private final long memberId;
        private final String content;
        private final LocalDateTime now;
        private final String idempotencyKey;

        @Setter
        private Long id;
    }

    // ---------------------------------------------------------------- 잠금·쓰기

    /** 회원 행을 공유 잠금으로 읽는다. 같은 트랜잭션이 끝날 때까지 탈퇴(UPDATE)가 기다린다. */
    Optional<MemberLock> lockMember(@Param("memberId") long memberId);

    /** 삭제되지 않은 게시글을 공유 잠금으로 확인한다. 진행 중인 게시글 삭제(배타 잠금)가 끝날 때까지 기다리고, 이미 삭제됐다면 비어 있다. */
    default boolean lockLivePost(long postId) {
        return selectLivePostForShare(postId) != null;
    }

    /** {@link #lockLivePost} 전용. 없거나 삭제됐으면 {@code null}. 직접 부르지 않는다. */
    Long selectLivePostForShare(@Param("postId") long postId);

    /**
     * 언급 대상 중 활성 회원의 ID를 공유 잠금으로 읽는다. 커밋 전까지 언급 대상의 탈퇴가 기다리므로 "활성 회원만 언급" 검사와 저장이 같은 스냅샷 위에서 일어난다. PK 범위를 오름차순으로
     * 읽으므로 잠금 순서가 일정하다. ID가 없으면 쿼리하지 않는다.
     */
    default List<Long> lockActiveMembers(Collection<Long> memberIds) {
        if (memberIds.isEmpty()) {
            return List.of();
        }
        return selectActiveMembersForShare(memberIds);
    }

    /** {@link #lockActiveMembers} 전용. {@code memberIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<Long> selectActiveMembersForShare(@Param("memberIds") Collection<Long> memberIds);

    /** @return 생성된 댓글 ID */
    default long insertComment(long postId, long memberId, String content, LocalDateTime now) {
        return insertComment(postId, memberId, content, now, null);
    }

    /** @return 생성된 댓글 ID. 같은 회원의 같은 키가 이미 있으면 {@link org.springframework.dao.DuplicateKeyException}이다. */
    default long insertComment(long postId, long memberId, String content, LocalDateTime now, String idempotencyKey) {
        NewComment comment = new NewComment(postId, memberId, content, now, idempotencyKey);
        insertCommentRow(comment);
        if (comment.getId() == null) {
            throw new IllegalStateException("comment id was not generated");
        }
        return comment.getId();
    }

    /** {@link #insertComment} 전용. 직접 부르지 않는다. */
    void insertCommentRow(@Param("comment") NewComment comment);

    /** 이 회원이 이 키로 만든 댓글(삭제된 댓글 포함). */
    Optional<KeyedComment> selectByIdempotencyKey(@Param("memberId") long memberId, @Param("key") String key);

    /**
     * 요청 순서(중복 제거 후)대로 넣는다. 조회는 {@code comment_mention.id} 순이므로 응답 순서가 요청 순서와 같다. 한 행에 INSERT 한 문장이며 호출자의 트랜잭션 안에서
     * 부른다.
     */
    default void insertMentions(long commentId, List<Long> memberIds, LocalDateTime now) {
        for (Long memberId : memberIds) {
            insertMention(commentId, memberId, now);
        }
    }

    /** {@link #insertMentions} 전용. 직접 부르지 않는다. */
    void insertMention(
            @Param("commentId") long commentId, @Param("memberId") long memberId, @Param("now") LocalDateTime now);

    /** 이 게시글에 속한, 삭제되지 않은 댓글을 배타 잠금으로 읽는다. 다른 게시글의 댓글 ID는 비어 있다. */
    Optional<LiveComment> lockLiveComment(@Param("postId") long postId, @Param("commentId") long commentId);

    /** R-4. 본문과 {@code updated_at}만 바꾼다. {@code updated_at > created_at}이면 수정된 댓글이다(작성 시 두 값은 같다). */
    void updateContent(
            @Param("commentId") long commentId,
            @Param("content") String content,
            @Param("updatedAt") LocalDateTime updatedAt);

    /** R-4. 현재 언급 회원 ID를 저장 순서({@code comment_mention.id})대로 읽는다. 댓글 행을 잠근 뒤에 부른다. */
    List<Long> selectMentionedMemberIds(@Param("commentId") long commentId);

    /**
     * R-4. 언급 한 행을 (comment_id, mentioned_member_id) 유일 키로 지운다. 존재하는 행에만 부른다(없는 키를 지우면 갭 잠금이 걸린다). 댓글의 언급을 조건 하나로 한꺼번에 지우는 SQL은
     * 두지 않는다.
     */
    void deleteMention(@Param("commentId") long commentId, @Param("memberId") long memberId);

    /** 행·본문·언급 행은 그대로 두고 삭제 시각만 채운다. */
    void softDelete(@Param("commentId") long commentId, @Param("deletedAt") LocalDateTime deletedAt);

    // ---------------------------------------------------------------- 조회

    default boolean livePostExists(long postId) {
        return selectLivePost(postId) != null;
    }

    /** {@link #livePostExists} 전용. 없거나 삭제됐으면 {@code null}. 직접 부르지 않는다. */
    Long selectLivePost(@Param("postId") long postId);

    /** 삭제된 댓글도 자리를 유지하므로 총 개수에 포함한다(게시글 {@code commentCount}와 다르다). */
    long count(@Param("postId") long postId);

    /** {@code CommentReader} 전용. 오래된순({@code created_at ASC, id ASC}). {@code idx_comment_post_id_created_at_id}를 그대로 따른다. */
    List<RawCommentRow> selectPage(
            @Param("postId") long postId, @Param("limit") int limit, @Param("offset") long offset);

    /** {@code CommentReader} 전용. */
    Optional<RawCommentRow> selectById(@Param("commentId") long commentId);

    /** 여러 댓글의 언급을 한 번에 읽는다(N+1 없음). 댓글별로 저장 순서({@code comment_mention.id})를 유지한다. ID가 없으면 쿼리하지 않는다. */
    default List<MentionRow> mentions(Collection<Long> commentIds) {
        if (commentIds.isEmpty()) {
            return List.of();
        }
        return selectMentions(commentIds);
    }

    /** {@link #mentions} 전용. {@code commentIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<MentionRow> selectMentions(@Param("commentIds") Collection<Long> commentIds);
}
