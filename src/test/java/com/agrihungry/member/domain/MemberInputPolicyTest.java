package com.agrihungry.member.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MemberInputPolicyTest {

    @Test
    @DisplayName("이메일은 앞뒤 공백을 제거하고 소문자로 정규화한다")
    void normalizeEmail_trimsAndLowercases() {
        assertThat(MemberInputPolicy.normalizeEmail("  Farmer@Example.COM \t")).isEqualTo("farmer@example.com");
    }

    @Test
    @DisplayName("이메일은 정규화 후 255자 이하여야 한다")
    void email_maxLengthAfterNormalization() {
        String domain = "@example.com";
        String ok = "a".repeat(255 - domain.length()) + domain;

        assertThat(MemberInputPolicy.isValidEmail(ok)).isTrue();
        assertThat(MemberInputPolicy.isValidEmail(" " + ok + " ")).isTrue();
        assertThat(MemberInputPolicy.isValidEmail("a" + ok)).isFalse();
    }

    @Test
    @DisplayName("비어 있거나 형태가 잘못된 이메일은 거부한다")
    void email_invalidShapes_rejected() {
        for (String bad : new String[] {
            null, "", "   ", "plain", "a@", "@b.com", "a@b", "a b@c.com", "a@@b.com", "a@b..com", ".a@b.com", "a.@b.com"
        }) {
            assertThat(MemberInputPolicy.isValidEmail(bad)).as("%s", bad).isFalse();
        }
        assertThat(MemberInputPolicy.isValidEmail("first.last+tag@sub.example.co.kr"))
                .isTrue();
    }

    @Test
    @DisplayName("비밀번호는 코드포인트 10개 이상, UTF-8 72바이트 이하이며 공백도 글자로 센다")
    void password_boundaries() {
        assertThat(MemberInputPolicy.isValidPassword("a".repeat(9))).isFalse();
        assertThat(MemberInputPolicy.isValidPassword("a".repeat(10))).isTrue();
        assertThat(MemberInputPolicy.isValidPassword(" ".repeat(10))).isTrue();
        assertThat(MemberInputPolicy.isValidPassword("a".repeat(72))).isTrue();
        assertThat(MemberInputPolicy.isValidPassword("a".repeat(73))).isFalse();
        // 한글 1자 = 3바이트: 24자 = 72바이트(허용), 25자 = 75바이트(거부)
        assertThat(MemberInputPolicy.isValidPassword("가".repeat(24))).isTrue();
        assertThat(MemberInputPolicy.isValidPassword("가".repeat(25))).isFalse();
        // 이모지는 UTF-16 2칸이지만 코드포인트 1개(4바이트): 9개는 짧고 10개는 40바이트로 허용
        assertThat(MemberInputPolicy.isValidPassword("😀".repeat(9))).isFalse();
        assertThat(MemberInputPolicy.isValidPassword("😀".repeat(10))).isTrue();
        assertThat(MemberInputPolicy.isValidPassword(null)).isFalse();
    }

    @Test
    @DisplayName("닉네임은 한글 완성형·영문·숫자 2~12자만 허용한다")
    void nickname_regex() {
        for (String ok : new String[] {"농부", "Farmer12", "영농새내기1", "가".repeat(12)}) {
            assertThat(ok.matches(MemberInputPolicy.NICKNAME_REGEX)).as(ok).isTrue();
        }
        for (String bad : new String[] {"가", "가".repeat(13), " 농부", "농부 ", "농 부", "ㄱㄴㄷ", "농부!", "농부\n", "ａｂ"}) {
            assertThat(bad.matches(MemberInputPolicy.NICKNAME_REGEX)).as(bad).isFalse();
        }
    }
}
