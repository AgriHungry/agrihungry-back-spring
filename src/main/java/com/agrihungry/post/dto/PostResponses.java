package com.agrihungry.post.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** 게시글 응답 모델. 시각은 KST 오프셋({@code +09:00}) ISO-8601 문자열이다. */
public final class PostResponses {

    private PostResponses() {}

    public record ItemRef(long itemId, String name) {}

    /** 목록 작성자. 탈퇴 회원은 {@code memberId}·프로필 이미지가 null이고 닉네임이 ‘탈퇴한 회원’이다. */
    public record AuthorSummary(Long memberId, String nickname, String profileImageUrl, boolean withdrawn) {}

    public record AuthorDetail(
            Long memberId,
            String nickname,
            String profileImageUrl,
            boolean withdrawn,
            @JsonProperty("isFollowing") boolean following) {}

    public record ImageRef(long imageId, String url) {}

    /**
     * P-3 응답. {@code url}은 업로더 전용 미리보기 경로(Authorization 필요), {@code expiresAt}은 임시 업로드 만료 시각({@code +09:00}). 만료 전 P-4·P-5의
     * {@code imageIds}로 첨부해야 한다.
     */
    public record UploadedImage(long imageId, String url, String expiresAt) {}

    public record PostRef(long postId, String title) {}

    public record PostSummary(
            long postId,
            String category,
            ItemRef item,
            String title,
            String excerpt,
            String thumbnailUrl,
            AuthorSummary author,
            long viewCount,
            long likeCount,
            long commentCount,
            boolean edited,
            String createdAt) {}

    public record PostDetail(
            long postId,
            String category,
            ItemRef item,
            String title,
            String content,
            List<ImageRef> images,
            AuthorDetail author,
            long viewCount,
            long likeCount,
            long commentCount,
            @JsonProperty("isLiked") boolean liked,
            @JsonProperty("isMine") boolean mine,
            boolean canDelete,
            boolean edited,
            String createdAt,
            String updatedAt,
            PostRef prevPost,
            PostRef nextPost) {}
}
