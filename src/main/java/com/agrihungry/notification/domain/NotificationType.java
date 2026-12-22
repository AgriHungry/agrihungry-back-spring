package com.agrihungry.notification.domain;

/**
 * 알림 종류(35 API 명세 v2 §6). 각 종류는 중복 판정용 원천({@link #sourceType})이 정해져 있다. 댓글과 언급은 원천이 같은 댓글이므로 같은 수신자에게 한 건만 저장된다.
 */
public enum NotificationType {
    /** 다른 회원이 나를 팔로우. 원천은 팔로우 관계 행. */
    FOLLOW("FOLLOW"),
    /** 내가 팔로우한 회원이 게시글 작성. 원천은 게시글. */
    FOLLOWING_POST("POST"),
    /** 다른 회원이 내 게시글에 댓글 작성. 원천은 댓글. */
    COMMENT("COMMENT"),
    /** 다른 회원이 댓글에서 나를 언급. 원천은 댓글. 같은 댓글의 COMMENT보다 우선한다(15 D15 가안). */
    MENTION("COMMENT");

    private final String sourceType;

    NotificationType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String sourceType() {
        return sourceType;
    }
}
