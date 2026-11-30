package com.agrihungry.post.domain;

import java.util.Optional;

/** 게시글 카테고리. 대문자 이름과 정확히 일치하는 값만 받는다(DB CHECK와 동일). */
public enum PostCategory {
    FREE,
    PEST,
    CROP;

    public static Optional<PostCategory> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (PostCategory category : values()) {
            if (category.name().equals(value)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
