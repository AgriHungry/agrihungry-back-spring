package com.agrihungry.member.domain;

/** 회원 상태. 탈퇴는 soft delete이며 이메일·닉네임 유일성은 ACTIVE에만 적용한다. */
public enum MemberStatus {
    ACTIVE,
    WITHDRAWN
}
