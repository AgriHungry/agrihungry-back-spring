package com.agrihungry.post.domain;

/** 목록 필터. 모두 선택이며 함께 주면 AND다. {@code keyword}는 이미 정규화된 값(없으면 null)이다. */
public record PostFilter(PostCategory category, Long itemId, String keyword) {}
