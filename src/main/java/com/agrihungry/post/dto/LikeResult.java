package com.agrihungry.post.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * P-7 좋아요 성공 응답. {@code likeCount}는 같은 트랜잭션에서 INSERT 직후 센 {@code post_like} 행 수이며 P-1·P-2·M-8·M-9의 {@code likeCount}와 같은
 * 정의다.
 */
public record LikeResult(
        long postId, @JsonProperty("isLiked") boolean liked, long likeCount) {}
