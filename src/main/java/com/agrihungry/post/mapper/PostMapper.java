package com.agrihungry.post.mapper;

import com.agrihungry.post.domain.PostFilter;
import com.agrihungry.post.domain.PostSort;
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
 * 게시글 SQL. 스키마는 W15({@code V202612010910})를 그대로 쓴다. SQL은 {@code mapper/post/PostMapper.xml}.
 *
 * <p>쓰기 트랜잭션은 서비스가 열고, 잠금 조회({@link #lockMember}·{@link #lockLivePost}·{@link #lockImages})는 그 안에서만 호출한다.
 *
 * <p>목록 요약·상세는 작성자 이미지 URL을 만드는 데 스프링 빈이 필요해 {@link com.agrihungry.post.repository.PostReader}가 부른다(docs/db/mybatis.md 2장).
 */
@Mapper
public interface PostMapper {

    String LIKE_ESCAPE = "!";

    record MemberLock(String role, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    record PostRow(
            long id,
            long memberId,
            String category,
            Long itemId,
            String title,
            String content,
            LocalDateTime createdAt) {}

    /**
     * {@code post_image} 한 행(V202612021000). 임시 업로드는 {@code postId}·{@code position}이 {@code null}이고 {@code expiresAt}이 있다.
     *
     * @param storage {@code LEGACY_PUBLIC}(기존 공개 URL 규칙) 또는 {@code PRIVATE}(비공개 게시글 이미지 버킷)
     */
    record ImageRow(
            long id,
            Long postId,
            Long memberId,
            String objectKey,
            String storage,
            String contentType,
            Integer byteSize,
            Integer position,
            LocalDateTime expiresAt,
            LocalDateTime createdAt) {

        public static final String PRIVATE = "PRIVATE";

        public boolean privateStorage() {
            return PRIVATE.equals(storage);
        }

        public boolean temporary() {
            return postId == null;
        }

        public ImageRow withPosition(int newPosition) {
            return new ImageRow(
                    id, postId, memberId, objectKey, storage, contentType, byteSize, newPosition, expiresAt, createdAt);
        }
    }

    /** 목록 썸네일(위치가 가장 작은 첨부). */
    record ThumbnailRow(long id, String storage, String objectKey) {}

    record PostLink(long id, String title) {}

    /** 목록 요약의 원본 열. {@code PostReader} 밖에서 쓰지 않는다. 첨부가 없으면 썸네일 세 값이 모두 {@code null}이다. */
    record RawSummaryRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            long authorId,
            String authorStatus,
            String authorNickname,
            String authorImageUrl,
            String authorImageKey,
            long viewCount,
            long likeCount,
            long commentCount,
            Long thumbnailId,
            String thumbnailStorage,
            String thumbnailKey) {}

    /** 상세의 원본 열. {@code PostReader} 밖에서 쓰지 않는다. */
    record RawDetailRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            long authorId,
            String authorStatus,
            String authorNickname,
            String authorImageUrl,
            String authorImageKey,
            long viewCount,
            long likeCount,
            long commentCount,
            boolean liked,
            boolean following) {}

    /** {@link #insertPost}의 파라미터. {@code useGeneratedKeys}가 {@code id}를 써 넣는다. */
    @Getter
    @RequiredArgsConstructor
    final class NewPost {
        private final long memberId;
        private final String category;
        private final Long itemId;
        private final String title;
        private final String content;
        private final LocalDateTime now;
        private final String idempotencyKey;

        @Setter
        private Long id;
    }

    // ---------------------------------------------------------------- 잠금·쓰기

    /** 회원 행을 공유 잠금으로 읽는다. 같은 트랜잭션이 끝날 때까지 탈퇴(UPDATE)가 기다린다. */
    Optional<MemberLock> lockMember(@Param("memberId") long memberId);

    /** 삭제되지 않은 게시글 행을 배타 잠금으로 읽는다. */
    Optional<PostRow> lockLivePost(@Param("postId") long postId);

    /** @return 생성된 게시글 ID */
    default long insertPost(
            long memberId, String category, Long itemId, String title, String content, LocalDateTime now) {
        return insertPost(memberId, category, itemId, title, content, now, null);
    }

    /** @return 생성된 게시글 ID. 같은 회원의 같은 키가 이미 있으면 {@link org.springframework.dao.DuplicateKeyException}이다. */
    default long insertPost(
            long memberId,
            String category,
            Long itemId,
            String title,
            String content,
            LocalDateTime now,
            String idempotencyKey) {
        NewPost post = new NewPost(memberId, category, itemId, title, content, now, idempotencyKey);
        insertPostRow(post);
        if (post.getId() == null) {
            throw new IllegalStateException("post id was not generated");
        }
        return post.getId();
    }

    /** {@link #insertPost} 전용. 직접 부르지 않는다. */
    void insertPostRow(@Param("post") NewPost post);

    /** 이 회원이 이 키로 만든 게시글 ID(삭제된 글 포함). 없으면 {@code null}. */
    Long selectPostIdByIdempotencyKey(@Param("memberId") long memberId, @Param("key") String key);

    void updatePost(
            @Param("postId") long postId,
            @Param("category") String category,
            @Param("itemId") Long itemId,
            @Param("title") String title,
            @Param("content") String content,
            @Param("editedAt") LocalDateTime editedAt);

    void softDelete(@Param("postId") long postId, @Param("deletedAt") LocalDateTime deletedAt);

    List<ImageRow> lockImages(@Param("postId") long postId);

    /** 요청한 이미지 행을 id 순서로 잠근다(첨부 대상 임시 업로드 포함). 게시글 이미지 잠금({@link #lockImages}) 뒤에 부른다. */
    default List<ImageRow> lockImagesById(Collection<Long> imageIds) {
        if (imageIds.isEmpty()) {
            return List.of();
        }
        return selectImagesByIdForUpdate(imageIds);
    }

    /** {@link #lockImagesById} 전용. {@code imageIds}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<ImageRow> selectImagesByIdForUpdate(@Param("imageIds") Collection<Long> imageIds);

    /** 잠근 임시 업로드를 첨부로 바꾼다(같은 id, 만료 해제). 이미 첨부된 행은 바꾸지 않는다. */
    int attachImage(@Param("imageId") long imageId, @Param("postId") long postId, @Param("position") int position);

    default void deleteImages(Collection<Long> imageIds) {
        if (imageIds.isEmpty()) {
            return;
        }
        deleteImagesById(imageIds);
    }

    /** {@link #deleteImages} 전용. 직접 부르지 않는다. */
    void deleteImagesById(@Param("imageIds") Collection<Long> imageIds);

    /**
     * 안정 식별자(id)와 나머지 값을 모두 유지한 채 새 위치로 다시 넣는다. 호출 전에 같은 행이 삭제되어 있어야 한다. 한 행에 INSERT 한 문장이며 호출자의 트랜잭션 안에서
     * 부른다.
     */
    default void insertImages(long postId, List<ImageRow> rows) {
        for (ImageRow row : rows) {
            insertImageRow(postId, row);
        }
    }

    /** {@link #insertImages} 전용. 직접 부르지 않는다. */
    void insertImageRow(@Param("postId") long postId, @Param("row") ImageRow row);

    // ---------------------------------------------------------------- 목록

    default long count(PostFilter filter) {
        return selectCount(categoryName(filter), filter.itemId(), likePattern(filter.keyword()));
    }

    /** {@link #count} 전용. 직접 부르지 않는다. */
    long selectCount(
            @Param("category") String category,
            @Param("itemId") Long itemId,
            @Param("keywordPattern") String keywordPattern);

    default List<Long> pageIds(PostFilter filter, PostSort sort, int limit, long offset) {
        return selectPageIds(categoryName(filter), filter.itemId(), likePattern(filter.keyword()), sort, limit, offset);
    }

    /** {@link #pageIds} 전용. 직접 부르지 않는다. */
    List<Long> selectPageIds(
            @Param("category") String category,
            @Param("itemId") Long itemId,
            @Param("keywordPattern") String keywordPattern,
            @Param("sort") PostSort sort,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /** {@code PostReader} 전용. 한 번의 쿼리로 목록 한 페이지를 읽는다. {@code ids}가 비면 SQL이 깨지므로 직접 부르지 않는다. */
    List<RawSummaryRow> selectSummaries(@Param("ids") Collection<Long> ids);

    // ---------------------------------------------------------------- 상세

    /** {@code PostReader} 전용. */
    Optional<RawDetailRow> selectDetail(@Param("postId") long postId, @Param("viewerId") Long viewerId);

    List<ImageRow> images(@Param("postId") long postId);

    /** 전체 노출 목록(created_at DESC, id DESC)에서 바로 아래(더 오래된) 게시글. */
    Optional<PostLink> previous(@Param("createdAt") LocalDateTime createdAt, @Param("id") long id);

    /** 전체 노출 목록에서 바로 위(더 새로운) 게시글. */
    Optional<PostLink> next(@Param("createdAt") LocalDateTime createdAt, @Param("id") long id);

    // ---------------------------------------------------------------- 내부

    private static String categoryName(PostFilter filter) {
        return filter.category() == null ? null : filter.category().name();
    }

    private static String likePattern(String keyword) {
        return keyword == null ? null : "%" + escapeLike(keyword) + "%";
    }

    /** LIKE 와일드카드({@code %}, {@code _})와 이스케이프 문자 자체를 문자 그대로 검색하도록 이스케이프한다. */
    static String escapeLike(String keyword) {
        return keyword.replace(LIKE_ESCAPE, LIKE_ESCAPE + LIKE_ESCAPE)
                .replace("%", LIKE_ESCAPE + "%")
                .replace("_", LIKE_ESCAPE + "_");
    }
}
