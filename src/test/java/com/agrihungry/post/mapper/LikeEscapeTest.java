package com.agrihungry.post.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LikeEscapeTest {

    @Test
    @DisplayName("LIKE 와일드카드와 이스케이프 문자(!)는 이스케이프하고 백슬래시는 그대로 둔다")
    void escapesWildcardsAndEscapeChar() {
        assertThat(PostMapper.escapeLike("100%_!\\")).isEqualTo("100!%!_!!\\");
        assertThat(PostMapper.escapeLike("plain 한글")).isEqualTo("plain 한글");
    }
}
