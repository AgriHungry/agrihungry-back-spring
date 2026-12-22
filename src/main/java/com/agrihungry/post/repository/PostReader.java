package com.agrihungry.post.repository;

import com.agrihungry.image.ProfileImageUrls;
import com.agrihungry.post.mapper.PostMapper;
import com.agrihungry.post.mapper.PostMapper.RawDetailRow;
import com.agrihungry.post.mapper.PostMapper.RawSummaryRow;
import com.agrihungry.post.mapper.PostMapper.ThumbnailRow;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 작성자 이미지 URL이 필요한 게시글 조회(목록 요약·상세). SQL은 {@link PostMapper}에 있고 여기서는 원본 열 행을 응답용 행으로 바꾸기만 한다(URL 계산에 스프링 빈
 * {@link ProfileImageUrls}가 필요하다, docs/db/mybatis.md 2장 예외). SQL이나 조건 로직을 더하지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class PostReader {

    private final PostMapper posts;
    private final ProfileImageUrls profileImages;

    public record AuthorRow(long memberId, String status, String nickname, String profileImageUrl) {
        public boolean withdrawn() {
            return !"ACTIVE".equals(status);
        }
    }

    public record SummaryRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            AuthorRow author,
            long viewCount,
            long likeCount,
            long commentCount,
            ThumbnailRow thumbnail) {}

    public record DetailRow(
            long id,
            String category,
            Long itemId,
            String title,
            String content,
            boolean edited,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            AuthorRow author,
            long viewCount,
            long likeCount,
            long commentCount,
            boolean liked,
            boolean following) {}

    /** 한 번의 쿼리로 목록 한 페이지의 요약을 모두 읽는다(행마다 추가 조회하지 않는다). 순서는 호출자가 맞춘다. ID가 없으면 쿼리하지 않는다. */
    public List<SummaryRow> summaries(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return posts.selectSummaries(ids).stream().map(this::summary).toList();
    }

    public Optional<DetailRow> detail(long postId, Long viewerId) {
        return posts.selectDetail(postId, viewerId).map(this::detailRow);
    }

    private SummaryRow summary(RawSummaryRow row) {
        return new SummaryRow(
                row.id(),
                row.category(),
                row.itemId(),
                row.title(),
                row.content(),
                row.edited(),
                row.createdAt(),
                author(
                        row.authorId(),
                        row.authorStatus(),
                        row.authorNickname(),
                        row.authorImageKey(),
                        row.authorImageUrl()),
                row.viewCount(),
                row.likeCount(),
                row.commentCount(),
                row.thumbnailId() == null
                        ? null
                        : new ThumbnailRow(row.thumbnailId(), row.thumbnailStorage(), row.thumbnailKey()));
    }

    private DetailRow detailRow(RawDetailRow row) {
        return new DetailRow(
                row.id(),
                row.category(),
                row.itemId(),
                row.title(),
                row.content(),
                row.edited(),
                row.createdAt(),
                row.updatedAt(),
                author(
                        row.authorId(),
                        row.authorStatus(),
                        row.authorNickname(),
                        row.authorImageKey(),
                        row.authorImageUrl()),
                row.viewCount(),
                row.likeCount(),
                row.commentCount(),
                row.liked(),
                row.following());
    }

    private AuthorRow author(long memberId, String status, String nickname, String imageKey, String storedUrl) {
        return new AuthorRow(memberId, status, nickname, profileImages.read(memberId, imageKey, storedUrl));
    }
}
