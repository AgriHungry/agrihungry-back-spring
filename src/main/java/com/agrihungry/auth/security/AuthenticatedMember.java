package com.agrihungry.auth.security;

import com.agrihungry.member.domain.MemberRole;

/**
 * 인증된 회원. 컨트롤러에서는 {@code @AuthenticationPrincipal AuthenticatedMember}로 받는다. 선택 인증 경로에서는 비로그인이면 {@code null}이다.
 *
 * @param sessionId 현재 기기의 세션(access token의 {@code sid})
 * @param authVersion access token의 {@code auth_version}. 세션·회원 값과 일치함이 확인된 값이며 비밀번호 변경의 조건부 UPDATE 기준이다
 */
public record AuthenticatedMember(long memberId, String sessionId, int authVersion, MemberRole role) {}
