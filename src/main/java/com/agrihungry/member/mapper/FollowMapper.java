package com.agrihungry.member.mapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 팔로우 관계 SQL(M-10~M-13). 스키마는 {@code V202612010935__create_follow.sql}을 그대로 쓴다(엔티티 없음). SQL은
 * {@code mapper/member/FollowMapper.xml}.
 *
 * <p>쓰기 트랜잭션은 서비스가 열고, 잠금 조회({@link #lockMemberStatus})는 그 안에서만 호출한다. 목록은 관계 생성 순서
 * {@code created_at DESC, id DESC}의 키셋 페이지이며 각각 {@code idx_follow_following_id_created_at_id}(팔로워)·
 * {@code idx_follow_follower_id_created_at_id}(팔로잉) 인덱스를 범위 조회한다.
 *
 * <p>목록 조회는 상대 회원의 이미지 URL을 만드는 데 스프링 빈이 필요해 {@link com.agrihungry.member.repository.FollowReader}가 부른다
 * (docs/db/mybatis.md 2.1).
 */
@Mapper
public interface FollowMapper {

    /** 목록 방향. 팔로워 목록은 대상이 {@code following_id}, 상대가 {@code follower_id}다. 컬럼은 XML의 {@code <choose>}가 고른다. */
    enum Direction {
        FOLLOWERS,
        FOLLOWINGS
    }

    /** 목록 한 줄의 원본 열. {@code FollowReader} 밖에서 쓰지 않는다. */
    record RawMemberRow(
            long followId,
            LocalDateTime followedAt,
            long memberId,
            String nickname,
            String bio,
            String profileImageUrl,
            String profileImageKey,
            boolean viewerFollows) {}

    /** {@link #insert}의 파라미터. {@code useGeneratedKeys}가 {@code id}를 써 넣는다. */
    @Getter
    @RequiredArgsConstructor
    final class NewFollow {
        private final long followerId;
        private final long followingId;
        private final LocalDateTime now;

        @Setter
        private Long id;
    }

    // ---------------------------------------------------------------- 회원 상태

    /** 활성 회원인지(잠금 없음). 목록의 대상 확인용. */
    default boolean isActive(long memberId) {
        return selectActiveMember(memberId) != null;
    }

    /** {@link #isActive} 전용. 없거나 비활성이면 {@code null}. 직접 부르지 않는다. */
    Integer selectActiveMember(@Param("memberId") long memberId);

    /**
     * 회원 행을 공유 잠금({@code FOR SHARE})으로 읽어 상태를 돌려준다. 트랜잭션이 끝날 때까지 같은 행의 배타 잠금(탈퇴의 {@code FOR UPDATE}·
     * {@code UPDATE})이 기다린다. 없으면 비어 있다.
     */
    Optional<String> lockMemberStatus(@Param("memberId") long memberId);

    // ---------------------------------------------------------------- 쓰기

    /**
     * 관계를 넣는다. 같은 관계가 이미 있으면 유일 키 {@code uk_follow_follower_id_following_id}가
     * {@link org.springframework.dao.DuplicateKeyException}을 던진다(동시 요청 포함).
     *
     * @return 생성된 관계 행 ID(알림 원천, W35)
     */
    default long insert(long followerId, long followingId, LocalDateTime now) {
        NewFollow follow = new NewFollow(followerId, followingId, now);
        insertRow(follow);
        if (follow.getId() == null) {
            throw new IllegalStateException("follow id was not generated");
        }
        return follow.getId();
    }

    /** {@link #insert} 전용. 직접 부르지 않는다. */
    void insertRow(@Param("follow") NewFollow follow);

    /** 탈퇴(M-6): 이 회원이 팔로우하는 관계를 모두 지운다. 반대 방향과 한 문장으로 합치지 않는다(docs/db/follow.md §7.4). */
    void deleteAllByFollower(@Param("memberId") long memberId);

    /** 탈퇴(M-6): 이 회원을 팔로우하는 관계를 모두 지운다. */
    void deleteAllByFollowing(@Param("memberId") long memberId);

    /** 관계를 물리 삭제한다(hard delete). 지운 행 수(0 또는 1). */
    int delete(@Param("followerId") long followerId, @Param("followingId") long followingId);

    // ---------------------------------------------------------------- 집계(D32)

    /** 유효 팔로워 수: 대상을 팔로우하는 활성 회원 관계 수. 팔로워 목록(M-11)에 보이는 회원 수와 같은 기준이다. */
    long countActiveFollowers(@Param("memberId") long memberId);

    // ---------------------------------------------------------------- 목록

    /**
     * {@code FollowReader} 전용. 한 페이지(최대 {@code limit}행)를 한 번의 쿼리로 읽는다. 상대 회원 중 비활성은 제외하고, 조회자의 팔로우 여부도 같은 쿼리에서
     * 계산한다(행마다 추가 조회 없음).
     *
     * @param viewerId 조회자. 게스트면 {@code null}이며 팔로우 여부는 모두 false다
     * @param afterCreatedAt 커서 위치의 관계 생성 시각. 이 위치({@code afterCreatedAt}, {@code afterId})보다 뒤(더 오래된) 행부터 읽는다.
     *     {@code null}이면 첫 페이지
     */
    List<RawMemberRow> selectPage(
            @Param("direction") Direction direction,
            @Param("ownerId") long ownerId,
            @Param("viewerId") Long viewerId,
            @Param("afterCreatedAt") LocalDateTime afterCreatedAt,
            @Param("afterId") Long afterId,
            @Param("limit") int limit);
}
