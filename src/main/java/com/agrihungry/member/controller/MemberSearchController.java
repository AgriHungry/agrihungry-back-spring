package com.agrihungry.member.controller;

import com.agrihungry.global.exception.FieldErrorDetail;
import com.agrihungry.global.exception.InvalidRequestException;
import com.agrihungry.member.repository.MemberSearchJdbcRepository;
import com.agrihungry.member.repository.MemberSearchJdbcRepository.MemberMatch;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * M-14 닉네임 접두 검색(댓글 언급 자동완성, W20). 회원 전용. 35 API 명세 v2 §2의 가안을 따른다: 활성 회원만, 기본·최대 10건, 닉네임·ID 오름차순. 멘션 대상 범위(예: 본인
 * 제외·팔로우 관계 우선)는 팀 확인 전이므로 좁히지 않는다.
 *
 * <ul>
 *   <li>{@code nickname}: 필수, 앞뒤 공백 제거 후 1~12 코드포인트(닉네임 최대 길이). 입력 중인 자모 등 닉네임 문자 규칙 밖의 값은 400이 아니라 일치 없음(빈 목록)이다.
 *       {@code %}·{@code _}는 문자 그대로 비교한다. 대소문자는 닉네임 유일성과 같은 콜레이션 규칙으로 구분하지 않는다.
 *   <li>{@code size}: 1~10, 생략 시 10. 범위 밖은 400 {@code INVALID_INPUT}.
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class MemberSearchController {

    static final int NICKNAME_MAX = 12;
    static final int DEFAULT_SIZE = 10;
    static final int MAX_SIZE = 10;

    private final MemberSearchJdbcRepository members;

    public record MemberSearchItem(long memberId, String nickname, String profileImageUrl) {}

    public record MemberSearchResponse(List<MemberSearchItem> content) {}

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<MemberSearchResponse> search(
            @RequestParam(required = false) String nickname, @RequestParam(required = false) Integer size) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        String prefix = nickname == null ? "" : nickname.strip();
        if (prefix.isEmpty()) {
            errors.add(new FieldErrorDetail("nickname", "nickname은 필수입니다."));
        } else if (prefix.codePointCount(0, prefix.length()) > NICKNAME_MAX) {
            errors.add(new FieldErrorDetail("nickname", "nickname은 " + NICKNAME_MAX + "자 이하여야 합니다."));
        }
        int limit = size == null ? DEFAULT_SIZE : size;
        if (limit < 1 || limit > MAX_SIZE) {
            errors.add(new FieldErrorDetail("size", "size는 1~" + MAX_SIZE + "이어야 합니다."));
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        List<MemberSearchItem> content = members.searchActiveByNicknamePrefix(prefix, limit).stream()
                .map(MemberSearchController::item)
                .toList();
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION)
                .body(new MemberSearchResponse(content));
    }

    private static MemberSearchItem item(MemberMatch match) {
        return new MemberSearchItem(match.memberId(), match.nickname(), match.profileImageUrl());
    }
}
