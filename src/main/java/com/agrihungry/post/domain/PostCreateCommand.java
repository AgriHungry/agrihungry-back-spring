package com.agrihungry.post.domain;

import java.util.List;

/** 검증·정규화가 끝난 작성 요청. {@code imageIds}는 비어 있을 수 있다. */
public record PostCreateCommand(
        PostCategory category, String title, String content, Long itemId, List<Long> imageIds) {}
