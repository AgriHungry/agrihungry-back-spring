package com.agrihungry.subscription.domain;

/** 결제 실패 안내가 끝난 이유({@code subscription_notice.result_code})와 그때의 상태({@code status}). */
public enum NoticeResult {
    /** 메일 서버가 받았다. */
    ACCEPTED("SENT"),
    /** 보내는 중에 끊겨 받았는지 모른다. 두 번 보내지 않으려고 다시 보내지 않는다. */
    OUTCOME_UNKNOWN("SENT"),
    /** 메일 발송이 꺼져 있다. */
    MAIL_OFF("SKIPPED"),
    /** 탈퇴했거나 메일 주소가 없다. */
    MEMBER_INACTIVE("SKIPPED"),
    /** 보내기 전에 상황이 바뀌었다(카드를 바꿔 결제됐다, 해지했다, 다시 구독했다 등). */
    STATE_CHANGED("SKIPPED"),
    /** 너무 늦었다(주기 처리가 오래 멈췄다). */
    STALE("SKIPPED"),
    /** 전달되지 않은 것이 확실한 실패가 시도 상한까지 이어졌다. */
    NOT_DELIVERED("FAILED");

    private final String status;

    NoticeResult(String status) {
        this.status = status;
    }

    public String status() {
        return status;
    }
}
