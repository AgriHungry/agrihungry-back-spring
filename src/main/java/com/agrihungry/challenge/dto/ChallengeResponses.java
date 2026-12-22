package com.agrihungry.challenge.dto;

import java.util.List;

/**
 * 챌린지 응답 모델(35 API 명세 6-2). 날짜는 {@code yyyy-MM-dd}, 시각은 KST 오프셋({@code +09:00}) ISO-8601 문자열이다. 인증 메모·사진은 {@link Checkin}으로만, 즉 본인 API(CH-8~CH-11)에서만
 * 내려간다.
 */
public final class ChallengeResponses {

    private ChallengeResponses() {}

    /**
     * 내 참여. 참여한 적 없는 회원·게스트는 {@code my} 자체가 null이다.
     *
     * @param status JOINED, COMPLETED, FAILED, QUIT
     * @param checkinCount 실제 인증 수(목표를 넘을 수 있다)
     */
    public record My(String status, int checkinCount, boolean checkedInToday, String joinedAt) {}

    /** CH-2·CH-7 목록 항목. {@link ChallengeDetail}에서 description·canDelete·createdAt을 뺀 것이다. */
    public record ChallengeSummary(
            long challengeId,
            String type,
            String title,
            String imageUrl,
            String startDate,
            String endDate,
            int goalCount,
            String status,
            long participantCount,
            boolean deleted,
            My my) {}

    /** CH-1·CH-3·CH-5. */
    public record ChallengeDetail(
            long challengeId,
            String type,
            String title,
            String description,
            String imageUrl,
            String startDate,
            String endDate,
            int goalCount,
            String status,
            long participantCount,
            boolean deleted,
            My my,
            boolean canDelete,
            String createdAt) {}

    /** CH-8~CH-10. 본인 인증만 내려간다. */
    public record Checkin(
            long checkinId, String date, String memo, String imageUrl, String createdAt, String updatedAt) {}

    /** CH-8. 내 인증 전체, 날짜 내림차순. */
    public record CheckinList(List<Checkin> content) {}
}
