package com.agrihungry.auth.token;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.auth.token.RefreshTokenCodec.ParsedRefreshToken;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RefreshTokenCodecTest {

    private final RefreshTokenCodec codec = new RefreshTokenCodec();

    @Test
    @DisplayName("토큰은 sid.secret 형식이고 파싱하면 sid와 SHA-256(Base64url) 해시만 얻는다")
    void newToken_parseRoundTrip() {
        String sid = codec.newSessionId();
        String token = codec.newToken(sid);

        ParsedRefreshToken parsed = codec.parse(token).orElseThrow();
        assertThat(parsed.sessionId()).isEqualTo(sid);
        assertThat(parsed.hash())
                .isEqualTo(RefreshTokenCodec.hash(token))
                .hasSize(43)
                .doesNotContain(token);
        assertThat(token).startsWith(sid + ".").hasSize(sid.length() + 1 + 43);
    }

    @Test
    @DisplayName("sid·secret은 호출마다 달라 추측할 수 없다")
    void tokens_areUnique() {
        Set<String> sids = new HashSet<>();
        Set<String> tokens = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String sid = codec.newSessionId();
            sids.add(sid);
            tokens.add(codec.newToken(sid));
        }
        assertThat(sids).hasSize(200);
        assertThat(tokens).hasSize(200);
    }

    @Test
    @DisplayName("형식이 어긋난 값(대문자 sid·짧은 secret·공백·키 주입 시도)은 파싱하지 않는다")
    void parse_rejectsMalformed() {
        String sid = codec.newSessionId();
        String secret = codec.newToken(sid).substring(sid.length() + 1);

        assertThat(codec.parse(null)).isEmpty();
        assertThat(codec.parse("")).isEmpty();
        assertThat(codec.parse(sid)).isEmpty();
        assertThat(codec.parse(sid + ".short")).isEmpty();
        assertThat(codec.parse(sid.toUpperCase() + "." + secret)).isEmpty();
        assertThat(codec.parse(sid + "." + secret + "x")).isEmpty();
        assertThat(codec.parse(" " + sid + "." + secret)).isEmpty();
        assertThat(codec.parse("x:*." + secret)).isEmpty();
        assertThat(codec.parse(sid + ":used." + secret)).isEmpty();
    }
}
