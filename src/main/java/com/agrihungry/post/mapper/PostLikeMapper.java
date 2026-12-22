package com.agrihungry.post.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 좋아요(P-7·P-8) SQL. W15 {@code post_like}를 그대로 쓰며 개수는 비정규화 없이 행을 센다. 잠금 조회는 서비스가 연 쓰기 트랜잭션 안에서만 호출한다. SQL은
 * {@code mapper/post/PostLikeMapper.xml}.
 */
@Mapper
public interface PostLikeMapper {

    /** 회원 상태를 공유 잠금으로 읽는다. 없으면 {@code null}. */
    String lockMemberStatus(@Param("memberId") long memberId);

    /** 삭제되지 않은 게시글 행을 공유 잠금으로 확인한다. 진행 중인 게시글 삭제({@code FOR UPDATE})가 끝날 때까지 기다린다. */
    default boolean lockLivePost(long postId) {
        return selectLivePostForShare(postId) != null;
    }

    /** {@link #lockLivePost} 전용. 없거나 삭제됐으면 {@code null}. 직접 부르지 않는다. */
    Long selectLivePostForShare(@Param("postId") long postId);

    /** 중복이면 {@code uk_post_like_post_member} 위반으로 {@code DuplicateKeyException}이다. */
    void insert(@Param("postId") long postId, @Param("memberId") long memberId, @Param("now") LocalDateTime now);

    int delete(@Param("postId") long postId, @Param("memberId") long memberId);

    /** 탈퇴(M-6): 이 회원이 누른 좋아요를 모두 hard delete한다. 이 회원의 글이 받은 다른 회원의 좋아요는 남는다. */
    void deleteAllByMember(@Param("memberId") long memberId);

    /** P-1·P-2 요약·상세의 {@code like_count} 서브쿼리와 같은 정의. */
    long count(@Param("postId") long postId);
}
