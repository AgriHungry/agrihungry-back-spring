package com.agrihungry.member.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 프로필 응답(M-1·M-2·M-7, 35 API 명세 v2 §2). 두 응답의 네 통계는 같은 쿼리·같은 기준이다(15 D32).
 *
 * <p>본인 응답의 {@code tier}는 유료 구독 등급({@code FREE}·{@code PLUS})이다.
 *
 * <p>노출 차이: 본인 응답만 {@code email}·{@code socialProviders}·{@code hasPassword}·{@code role}·가입 시각 {@code createdAt}(오프셋 포함
 * ISO-8601)을 담는다. 공개 응답은 이메일·소셜 식별자·권한을 담지 않고 가입일 {@code joinedAt}({@code YYYY-MM-DD}, KST)과 조회자 기준 {@code isMe}·
 * {@code isFollowing}을 담는다.
 */
public final class ProfileResponses {

    private ProfileResponses() {}

    public record MyProfile(
            long memberId,
            String nickname,
            String bio,
            String profileImageUrl,
            long postCount,
            long receivedLikeCount,
            long followingCount,
            long followerCount,
            String email,
            List<String> socialProviders,
            boolean hasPassword,
            String role,
            String createdAt,
            String tier) {}

    /** M-3 응답. 성공 시 항상 사용할 수 있는 공개 URL이다(만들 수 없으면 503). */
    public record ProfileImage(String profileImageUrl) {}

    public record PublicProfile(
            long memberId,
            String nickname,
            String bio,
            String profileImageUrl,
            long postCount,
            long receivedLikeCount,
            long followingCount,
            long followerCount,
            String joinedAt,
            @JsonProperty("isMe") boolean me,
            @JsonProperty("isFollowing") boolean following) {}
}
