package com.agrihungry.post.domain;

import java.util.List;

/**
 * 검증·정규화가 끝난 부분 수정 요청. 생략과 null을 구분한다.
 *
 * <ul>
 *   <li>{@code category}·{@code title}·{@code content}: null이면 생략(유지)
 *   <li>{@code itemIdPresent}: true이고 {@code itemId}가 null이면 품목 해제
 *   <li>{@code imageIds}: null이면 생략(유지), 빈 목록이면 모두 해제
 * </ul>
 */
public record PostPatchCommand(
        PostCategory category, String title, String content, boolean itemIdPresent, Long itemId, List<Long> imageIds) {}
