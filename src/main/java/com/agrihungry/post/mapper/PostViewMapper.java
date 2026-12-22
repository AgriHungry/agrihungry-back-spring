package com.agrihungry.post.mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 일별 조회 기록 SQL(W15 {@code post_daily_view}). 하루 한 행은 두 UNIQUE({@code uk_post_daily_view_member}·{@code uk_post_daily_view_guest})가
 * 보장하고, 같은 키가 이미 있으면 아무것도 바꾸지 않는다. SQL은 {@code mapper/post/PostViewMapper.xml}. 기록 진입점은 {@code PostViewService}다.
 */
@Mapper
public interface PostViewMapper {

    /**
     * 삭제되지 않은 게시글에만 한 행을 넣는다(없거나 삭제된 글이면 0행). 회원·비회원 중 정확히 하나만 값이 있어야 한다({@code ck_post_daily_view_viewer}).
     * 영향 행 수는 드라이버의 found-rows 설정에 따라 중복 시에도 1일 수 있어 돌려주지 않는다.
     */
    void recordOncePerDay(
            @Param("postId") long postId,
            @Param("viewDate") LocalDate viewDate,
            @Param("memberId") Long memberId,
            @Param("guestHash") byte[] guestHash,
            @Param("now") LocalDateTime now);
}
