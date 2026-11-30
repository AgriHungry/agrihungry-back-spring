package com.agrihungry.member.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 팔로우 API 응답(35 API 명세 v2 §2 M-10~M-12). */
public final class FollowResponses {

    private FollowResponses() {}

    /**
     * 팔로워·팔로잉 목록 항목({@code MemberListItem}). 게스트의 {@code isFollowing}·{@code isMe}는 false다(§0 응답 기본값).
     *
     * @param following 조회자가 이 회원을 팔로우하는지
     * @param me 이 회원이 조회자 본인인지
     */
    public record MemberListItem(
            long memberId,
            String nickname,
            String bio,
            String profileImageUrl,
            @JsonProperty("isFollowing") boolean following,
            @JsonProperty("isMe") boolean me) {}

    /**
     * M-12 성공 응답. {@code followerCount}는 커밋 직전 같은 트랜잭션에서 센 대상의 유효 팔로워 수다(D32).
     *
     * @param memberId 팔로우 대상
     */
    public record FollowResult(
            long memberId, @JsonProperty("isFollowing") boolean following, long followerCount) {}
}
