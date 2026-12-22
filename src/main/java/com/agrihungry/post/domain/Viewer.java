package com.agrihungry.post.domain;

import com.agrihungry.member.domain.MemberRole;

/** 로그인한 조회·작성 주체. 비로그인은 {@code null}로 표현한다. */
public record Viewer(long memberId, MemberRole role) {}
