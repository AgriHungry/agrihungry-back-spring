package com.agrihungry.post.view;

import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 일별 조회 기록 SQL(W15 {@code post_daily_view}). 하루 한 행은 두 UNIQUE({@code uk_post_daily_view_member}·{@code uk_post_daily_view_guest})가
 * 보장하고, 같은 키가 이미 있으면 아무것도 바꾸지 않는다.
 */
@Repository
@RequiredArgsConstructor
class PostViewJdbcRepository {

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 삭제되지 않은 게시글에만 한 행을 넣는다(없거나 삭제된 글이면 0행). 회원·비회원 중 정확히 하나만 값이 있어야 한다({@code ck_post_daily_view_viewer}).
     * 영향 행 수는 드라이버의 found-rows 설정에 따라 중복 시에도 1일 수 있어 돌려주지 않는다.
     */
    void recordOncePerDay(long postId, LocalDate viewDate, Long memberId, byte[] guestHash, LocalDateTime now) {
        jdbc.update(
                "INSERT INTO post_daily_view (post_id, view_date, member_id, guest_hash, created_at)"
                        + " SELECT p.id, :viewDate, :memberId, :guestHash, :now FROM post p"
                        + " WHERE p.id = :postId AND p.deleted_at IS NULL"
                        + " ON DUPLICATE KEY UPDATE post_id = post_daily_view.post_id",
                new MapSqlParameterSource()
                        .addValue("postId", postId)
                        .addValue("viewDate", viewDate)
                        .addValue("memberId", memberId, Types.BIGINT)
                        .addValue("guestHash", guestHash, Types.VARBINARY)
                        .addValue("now", now));
    }
}
