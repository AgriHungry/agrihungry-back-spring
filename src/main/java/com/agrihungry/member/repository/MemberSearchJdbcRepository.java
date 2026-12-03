package com.agrihungry.member.repository;

import com.agrihungry.image.ProfileImageUrls;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * M-14 닉네임 접두 검색. {@code active_nickname}은 활성 회원에만 값이 있는 생성 컬럼(UNIQUE 인덱스)이므로 탈퇴 회원은 자연히 제외되고 접두 {@code LIKE}가 인덱스 범위로
 * 읽힌다. 검색어의 {@code %}·{@code _}·이스케이프 문자는 문자 그대로 비교한다.
 */
@Repository
@RequiredArgsConstructor
public class MemberSearchJdbcRepository {

    private static final char ESCAPE = '!';

    private final NamedParameterJdbcTemplate jdbc;
    private final ProfileImageUrls profileImages;

    public record MemberMatch(long memberId, String nickname, String profileImageUrl) {}

    public List<MemberMatch> searchActiveByNicknamePrefix(String prefix, int limit) {
        return jdbc.query(
                "SELECT id, nickname, profile_image_url, profile_image_key FROM member"
                        + " WHERE active_nickname LIKE :prefix ESCAPE '!'"
                        + " ORDER BY active_nickname ASC, id ASC LIMIT :limit",
                new MapSqlParameterSource()
                        .addValue("prefix", escapeLike(prefix) + "%")
                        .addValue("limit", limit),
                (rs, i) -> new MemberMatch(
                        rs.getLong("id"),
                        rs.getString("nickname"),
                        profileImages.read(
                                rs.getLong("id"),
                                rs.getString("profile_image_key"),
                                rs.getString("profile_image_url"))));
    }

    static String escapeLike(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ESCAPE || c == '%' || c == '_') {
                out.append(ESCAPE);
            }
            out.append(c);
        }
        return out.toString();
    }
}
