package com.agrihungry.comment.dto;

import com.agrihungry.post.dto.PostResponses.AuthorSummary;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * R-1·R-2·R-4 댓글 응답(35 API 명세 v2 §4). 삭제된 댓글은 자리만 남기고 {@code author:null, content:null, mentions:[], deleted:true, isMine:false,
 * canDelete:false, canEdit:false, edited:false}로 내린다. {@code canEdit}은 보는 사람이 작성자 본인이고 삭제되지 않았을 때만 true다(ADMIN도 수정은 불가).
 * {@code edited}는 {@code updated_at > created_at}, {@code updatedAt}은 수정된 적 없으면 {@code createdAt}과 같다. 삭제 자리의 {@code updatedAt}은 삭제 시각을
 * 드러내지 않도록 {@code createdAt}과 같게 내린다. 시각은 {@code +09:00} 오프셋 ISO-8601 문자열이다.
 */
public record CommentResponse(
        long commentId,
        AuthorSummary author,
        String content,
        List<Mention> mentions,
        boolean deleted,
        @JsonProperty("isMine") boolean mine,
        boolean canDelete,
        String createdAt,
        boolean canEdit,
        boolean edited,
        String updatedAt) {

    /** 언급된 회원. 이후 탈퇴한 회원은 공개 규칙에 따라 {@code memberId:null, nickname:"탈퇴한 회원"}이다. */
    public record Mention(Long memberId, String nickname) {}
}
