package com.agrihungry.member.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M-14 검색어 이스케이프(DB 없음). SQL의 {@code ESCAPE '!'}와 짝이다. */
class MemberSearchEscapeTest {

    @Test
    @DisplayName("%·_·!만 !로 이스케이프하고 나머지(따옴표·백슬래시·한글)는 그대로 둔다")
    void escapesWildcards() {
        assertThat(MemberSearchMapper.escapeLike("100%_!\\'\"")).isEqualTo("100!%!_!!\\'\"");
        assertThat(MemberSearchMapper.escapeLike("plain 한글")).isEqualTo("plain 한글");
    }

    @Test
    @DisplayName("접두 검색은 이스케이프한 검색어 뒤에 %를 붙여 바인딩한다")
    void appendsPrefixWildcard() {
        MemberSearchMapper mapper = mock(MemberSearchMapper.class);
        when(mapper.selectActiveByNicknamePrefix("a_%", 3)).thenCallRealMethod();

        mapper.selectActiveByNicknamePrefix("a_%", 3);

        verify(mapper).selectActiveByNicknamePattern("a!_!%%", 3);
    }
}
