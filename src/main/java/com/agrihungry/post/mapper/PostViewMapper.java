package com.agrihungry.post.mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.DuplicateKeyException;

/**
 * 일별 조회 기록 SQL(W15 {@code post_daily_view}). 하루 한 행은 두 UNIQUE({@code uk_post_daily_view_member}·{@code uk_post_daily_view_guest})가
 * 보장하고, 같은 키가 이미 있으면 아무것도 바꾸지 않는다.
 * 누적 조회수({@code post.view_count})는 행이 새로 들어갈 때만 1 올린다. SQL은 {@code mapper/post/PostViewMapper.xml}. 기록 진입점은 {@code PostViewService}다.
 */
@Mapper
public interface PostViewMapper {

    /**
     * 삭제되지 않은 게시글에만 한 행을 넣고 누적 조회수를 1 올린다(없거나 삭제된 글, 이미 기록한 조회자면 아무것도 바꾸지 않는다). 회원·비회원 중 정확히 하나만 값이 있어야
     * 한다({@code ck_post_daily_view_viewer}). <b>호출자는 트랜잭션 안에서 불러야 한다.</b>
     *
     * <p>게시글 행을 먼저 {@code FOR UPDATE}로 잠근다. INSERT의 FK 검사가 잡는 공유 잠금을 UPDATE 때 배타 잠금으로 올리면 같은 글의 동시 조회끼리 교착하기 때문이다.
     */
    default void recordOncePerDay(long postId, LocalDate viewDate, Long memberId, byte[] guestHash, LocalDateTime now) {
        if (lockLivePost(postId) == null) {
            return;
        }
        try {
            insertView(postId, viewDate, memberId, guestHash, now);
        } catch (DuplicateKeyException e) {
            return;
        }
        incrementViewCount(postId);
    }

    /** 삭제되지 않은 게시글 행을 배타 잠금하고 ID를 돌려준다. 없거나 삭제됐으면 {@code null}. */
    Long lockLivePost(@Param("postId") long postId);

    void insertView(
            @Param("postId") long postId,
            @Param("viewDate") LocalDate viewDate,
            @Param("memberId") Long memberId,
            @Param("guestHash") byte[] guestHash,
            @Param("now") LocalDateTime now);

    void incrementViewCount(@Param("postId") long postId);
}
