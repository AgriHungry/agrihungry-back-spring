package com.agrihungry.notification.dto;

import com.agrihungry.notification.domain.NotificationType;
import com.agrihungry.post.dto.PostResponses.AuthorSummary;

/**
 * N-1·N-3의 {@code Notification}(35 API 명세 v2 §6).
 *
 * @param actor {@code MemberSummary}. 탈퇴 회원은 {@code memberId:null, nickname:"탈퇴한 회원", profileImageUrl:null, withdrawn:true}
 * @param target 종류별 대상. 대상 게시글이나 댓글(또는 댓글의 게시글)이 삭제됐으면 {@code null}이다(2026-12-04 요청자 결정, 15 D15). 알림 자체는 목록·미읽음
 *     수에 남는다. 필드는 생략하지 않고 {@code "target": null}로 내린다
 * @param message 서버가 만든 표시 문구(가안)
 */
public record NotificationResponse(
        long notificationId,
        NotificationType type,
        AuthorSummary actor,
        Target target,
        String message,
        boolean read,
        String createdAt) {

    /** 대상. 종류별로 필드가 다르며 API v2 §6 표의 형태를 그대로 따른다. */
    public sealed interface Target permits MemberTarget, PostTarget, CommentTarget {}

    /** FOLLOW: {@code {type:"MEMBER", memberId}}. 탈퇴한 회원이면 공개 응답 규칙에 따라 {@code memberId:null}. */
    public record MemberTarget(String type, Long memberId) implements Target {
        public MemberTarget(Long memberId) {
            this("MEMBER", memberId);
        }
    }

    /** FOLLOWING_POST: {@code {type:"POST", postId}}. */
    public record PostTarget(String type, long postId) implements Target {
        public PostTarget(long postId) {
            this("POST", postId);
        }
    }

    /**
     * COMMENT·MENTION: 댓글이 살아 있으면 {@code {type:"POST", postId, commentId, commentDeleted:false}}, 댓글만 삭제됐으면
     * {@code {type:"POST", postId, commentId:null, commentDeleted:true}}(2026-12-17 요청자 결정). 삭제된 댓글의 id는 내리지 않아 그 댓글을 가리키는 링크가
     * 생기지 않는다.
     */
    public record CommentTarget(String type, long postId, Long commentId, boolean commentDeleted) implements Target {
        public static CommentTarget live(long postId, long commentId) {
            return new CommentTarget("POST", postId, commentId, false);
        }

        public static CommentTarget commentDeleted(long postId) {
            return new CommentTarget("POST", postId, null, true);
        }
    }

    /** N-2. */
    public record UnreadCount(long count) {}
}
