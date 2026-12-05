package com.agrihungry.post.domain;

import java.util.Optional;

/**
 * 목록 정렬. 허용 값은 이 상수뿐이며 ORDER BY 조각은 {@code mapper/post/PostMapper.xml}의 고정 문자열이라 사용자 입력이 SQL에 들어가지 않는다. 모든 정렬은
 * {@code created_at DESC, id DESC}로 동률을 정한다. 개수 정렬은 필터에 걸린 행에 대해서만 상관 서브쿼리로 센다.
 */
public enum PostSort {
    CREATED_AT("createdAt,desc"),
    VIEW_COUNT("viewCount,desc"),
    LIKE_COUNT("likeCount,desc");

    private final String parameter;

    PostSort(String parameter) {
        this.parameter = parameter;
    }

    public static Optional<PostSort> parse(String value) {
        for (PostSort sort : values()) {
            if (sort.parameter.equals(value)) {
                return Optional.of(sort);
            }
        }
        return Optional.empty();
    }
}
