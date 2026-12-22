package com.agrihungry.member.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * M-14 닉네임 접두 검색 SQL. {@code active_nickname}은 활성 회원에만 값이 있는 생성 컬럼(UNIQUE 인덱스)이므로 탈퇴 회원은 자연히 제외되고 접두 {@code LIKE}가
 * 인덱스 범위로 읽힌다. 검색어의 {@code %}·{@code _}·이스케이프 문자는 문자 그대로 비교한다. SQL은 {@code mapper/member/MemberSearchMapper.xml}.
 *
 * <p>호출자는 이미지 URL을 만드는 {@link com.agrihungry.member.repository.MemberSearchReader}를 쓴다(docs/db/mybatis.md 2.1).
 */
@Mapper
public interface MemberSearchMapper {

    /** 검색 결과 한 건의 원본 열. {@code MemberSearchReader} 밖에서 쓰지 않는다. */
    record RawMemberMatch(long memberId, String nickname, String profileImageUrl, String profileImageKey) {}

    /** {@code MemberSearchReader} 전용. 닉네임·ID 오름차순. */
    default List<RawMemberMatch> selectActiveByNicknamePrefix(String prefix, int limit) {
        return selectActiveByNicknamePattern(escapeLike(prefix) + "%", limit);
    }

    /** {@link #selectActiveByNicknamePrefix} 전용. {@code pattern}은 이스케이프를 마친 {@code LIKE} 패턴이다. 직접 부르지 않는다. */
    List<RawMemberMatch> selectActiveByNicknamePattern(@Param("pattern") String pattern, @Param("limit") int limit);

    /** LIKE 와일드카드({@code %}, {@code _})와 이스케이프 문자({@code !}) 자체를 문자 그대로 비교하도록 이스케이프한다. */
    static String escapeLike(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '!' || c == '%' || c == '_') {
                out.append('!');
            }
            out.append(c);
        }
        return out.toString();
    }
}
