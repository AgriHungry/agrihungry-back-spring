package com.agrihungry.auth.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.auth.oauth.ProviderTokenCipherException.Reason;
import com.agrihungry.member.domain.SocialProvider;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 제공자 token 암호화(AES-256-GCM, 버전·AAD). 키·token은 실행마다 만든 합성 값이다. */
class ProviderTokenCipherTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN = "ya29.synthetic-" + Long.toHexString(RANDOM.nextLong());
    private static final long MEMBER = 42L;

    private final byte[] key1 = random(32);
    private final byte[] key2 = random(32);
    private final byte[] jwt = random(48);

    @Test
    @DisplayName("왕복: 같은 제공자·회원으로 원문을 되찾고, 형식은 v<버전>:nonce:암호문이다")
    void roundTrip() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1), 1);

        for (SocialProvider provider : SocialProvider.values()) {
            String envelope = cipher.encrypt(provider, MEMBER, TOKEN);

            assertThat(envelope).startsWith("v1:").doesNotContain(TOKEN);
            assertThat(envelope.split(":")).hasSize(3);
            assertThat(Base64.getUrlDecoder().decode(envelope.split(":")[1])).hasSize(12);
            assertThat(cipher.decrypt(provider, MEMBER, envelope)).isEqualTo(TOKEN);
        }
    }

    @Test
    @DisplayName("호출마다 새 96비트 nonce: 같은 입력이라도 암호문이 다르다")
    void freshNonceEachCall() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1), 1);
        Set<String> nonces = new HashSet<>();
        Set<String> envelopes = new HashSet<>();

        for (int i = 0; i < 50; i++) {
            String envelope = cipher.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);
            envelopes.add(envelope);
            nonces.add(envelope.split(":")[1]);
        }

        assertThat(envelopes).hasSize(50);
        assertThat(nonces).hasSize(50);
    }

    @Test
    @DisplayName("AAD: 다른 회원·다른 제공자로는 풀리지 않는다(태그 실패)")
    void boundToMemberAndProvider() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1), 1);
        String envelope = cipher.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);

        assertReason(() -> cipher.decrypt(SocialProvider.GOOGLE, MEMBER + 1, envelope), Reason.AUTHENTICATION_FAILED);
        assertReason(() -> cipher.decrypt(SocialProvider.NAVER, MEMBER, envelope), Reason.AUTHENTICATION_FAILED);
    }

    @Test
    @DisplayName("버전: 접두어를 다른 버전으로 바꾸면 같은 키 바이트라도 AAD가 달라 풀리지 않는다")
    void boundToKeyVersion() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1, 2, key1.clone()), 1);
        String envelope = cipher.encrypt(SocialProvider.NAVER, MEMBER, TOKEN);

        assertReason(
                () -> cipher.decrypt(SocialProvider.NAVER, MEMBER, "v2" + envelope.substring(2)),
                Reason.AUTHENTICATION_FAILED);
    }

    @Test
    @DisplayName("회전: 활성 버전을 바꿔도 이전 버전 키로 남은 암호문을 푼다. 이전 키를 빼면 KEY_UNAVAILABLE")
    void rotationAndMissingKey() {
        String old = cipher(Map.of(1, key1), 1).encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);

        ProviderTokenCipher rotated = cipher(Map.of(1, key1, 2, key2), 2);
        assertThat(rotated.decrypt(SocialProvider.GOOGLE, MEMBER, old)).isEqualTo(TOKEN);
        assertThat(rotated.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN)).startsWith("v2:");

        ProviderTokenCipher withoutOld = cipher(Map.of(2, key2), 2);
        assertReason(() -> withoutOld.decrypt(SocialProvider.GOOGLE, MEMBER, old), Reason.KEY_UNAVAILABLE);
    }

    @Test
    @DisplayName("다른 키(같은 버전 번호): 태그 실패")
    void wrongKey() {
        String envelope = cipher(Map.of(1, key1), 1).encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);

        assertReason(
                () -> cipher(Map.of(1, key2), 1).decrypt(SocialProvider.GOOGLE, MEMBER, envelope),
                Reason.AUTHENTICATION_FAILED);
    }

    @Test
    @DisplayName("변조: nonce·암호문 한 바이트만 바꿔도 태그 실패, 형식이 틀리면 MALFORMED")
    void tamperAndMalformed() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1), 1);
        String envelope = cipher.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);
        String[] parts = envelope.split(":");

        for (int part = 1; part <= 2; part++) {
            byte[] bytes = Base64.getUrlDecoder().decode(parts[part]);
            bytes[bytes.length - 1] ^= 0x01;
            String[] tampered = parts.clone();
            tampered[part] = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            assertReason(
                    () -> cipher.decrypt(SocialProvider.GOOGLE, MEMBER, String.join(":", tampered)),
                    Reason.AUTHENTICATION_FAILED);
        }

        String shortNonce = parts[0] + ":" + parts[1].substring(1) + ":" + parts[2];
        for (String malformed : new String[] {
            null,
            "",
            TOKEN,
            "v0:" + parts[1] + ":" + parts[2],
            "v01:" + parts[1] + ":" + parts[2],
            "x1:" + parts[1] + ":" + parts[2],
            parts[0] + ":" + parts[1],
            envelope + ":extra",
            parts[0] + ":" + parts[1] + ":" + parts[2].substring(0, 10),
            parts[0] + ":" + parts[1] + "=:" + parts[2],
            shortNonce
        }) {
            assertReason(() -> cipher.decrypt(SocialProvider.GOOGLE, MEMBER, malformed), Reason.MALFORMED);
        }
    }

    @Test
    @DisplayName("설정 검증: 32바이트가 아닌 키·잘못된 버전·활성 버전 없음·빈 키 묶음·JWT 키와 같은 바이트는 거부하고 메시지에 키가 없다")
    void validatesConfiguration() {
        String encoded = Base64.getEncoder().encodeToString(key1);
        Map<Integer, byte[]> nullKey = new HashMap<>();
        nullKey.put(1, null);
        Map<Integer, byte[]> nullVersion = new HashMap<>();
        nullVersion.put(null, key1);
        Object[][] invalid = {
            {Map.of(1, random(16)), 1, jwt},
            {Map.of(1, random(33)), 1, jwt},
            {nullKey, 1, jwt},
            {nullVersion, 1, jwt},
            {Map.of(0, key1), 0, jwt},
            {Map.of(-1, key1), -1, jwt},
            {Map.of(1, key1), 2, jwt},
            {Map.of(), 1, jwt},
            {null, 1, jwt},
            {Map.of(1, key1), 1, null},
            {Map.of(1, key1), 1, new byte[0]},
            {Map.of(1, key1), 1, key1.clone()},
            {Map.of(1, key2, 2, key1), 1, key1.clone()},
        };
        for (Object[] args : invalid) {
            @SuppressWarnings("unchecked")
            Map<Integer, byte[]> keys = (Map<Integer, byte[]>) args[0];
            assertThatThrownBy(() -> new ProviderTokenCipher(keys, (Integer) args[1], (byte[]) args[2]))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasNoCause()
                    .message()
                    .doesNotContain(encoded);
        }
    }

    @Test
    @DisplayName("방어 복사: 생성 뒤 호출자의 키 배열을 바꿔도 결과가 같고, 호출자 배열은 바뀌지 않는다")
    void defensiveCopy() {
        byte[] supplied = key1.clone();
        byte[] jwtSupplied = jwt.clone();
        ProviderTokenCipher cipher = new ProviderTokenCipher(Map.of(1, supplied), 1, jwtSupplied);
        assertThat(supplied).isEqualTo(key1);
        assertThat(jwtSupplied).isEqualTo(jwt);

        String envelope = cipher.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);
        Arrays.fill(supplied, (byte) 0);

        assertThat(cipher.decrypt(SocialProvider.GOOGLE, MEMBER, envelope)).isEqualTo(TOKEN);
        assertThat(cipher(Map.of(1, key1), 1).decrypt(SocialProvider.GOOGLE, MEMBER, envelope))
                .isEqualTo(TOKEN);
    }

    @Test
    @DisplayName("입력 검증: 빈·공백·비ASCII·너무 긴 token, 회원 0·제공자 null은 거부하고 메시지에 token이 없다")
    void validatesInputs() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1), 1);
        String secretish = "secret-" + TOKEN;
        for (String bad : new String[] {
            null, "", "   ", secretish + " x", secretish + "\n", secretish + "한", "a".repeat(4097) + secretish
        }) {
            assertThatThrownBy(() -> cipher.encrypt(SocialProvider.GOOGLE, MEMBER, bad))
                    .isInstanceOf(IllegalArgumentException.class)
                    .message()
                    .doesNotContain(secretish);
        }
        assertThat(cipher.encrypt(SocialProvider.GOOGLE, MEMBER, "a".repeat(4096)))
                .isNotBlank();
        assertThatThrownBy(() -> cipher.encrypt(SocialProvider.GOOGLE, 0, TOKEN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(null, MEMBER, TOKEN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.decrypt(SocialProvider.GOOGLE, -1, "v1:x:y"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("비노출: toString·예외 메시지에 키(원본·Base64)·token·암호문이 없다")
    void noSensitiveText() {
        ProviderTokenCipher cipher = cipher(Map.of(1, key1, 2, key2), 2);
        String envelope = cipher.encrypt(SocialProvider.GOOGLE, MEMBER, TOKEN);

        String text = cipher.toString();
        assertThat(text).isEqualTo("ProviderTokenCipher[activeKeyVersion=2, keyVersions=2]");
        assertSafe(text, envelope);

        for (Runnable failing : new Runnable[] {
            () -> cipher.decrypt(SocialProvider.NAVER, MEMBER, envelope),
            () -> cipher.decrypt(SocialProvider.GOOGLE, MEMBER, envelope.replace("v2:", "v9:")),
            () -> cipher.decrypt(SocialProvider.GOOGLE, MEMBER, envelope + "!")
        }) {
            assertThatThrownBy(failing::run)
                    .isInstanceOf(ProviderTokenCipherException.class)
                    .hasNoCause()
                    .satisfies(e -> assertSafe(e.getMessage() + e, envelope));
        }
    }

    private void assertSafe(String text, String envelope) {
        assertThat(text)
                .doesNotContain(TOKEN, envelope, envelope.split(":")[1], envelope.split(":")[2])
                .doesNotContain(
                        Base64.getEncoder().encodeToString(key1),
                        Base64.getEncoder().encodeToString(key2))
                .doesNotContain(new String(key1, StandardCharsets.ISO_8859_1));
    }

    private static void assertReason(Runnable call, Reason reason) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        ProviderTokenCipherException.class,
                        e -> assertThat(e.reason()).isEqualTo(reason))
                .hasNoCause();
    }

    private ProviderTokenCipher cipher(Map<Integer, byte[]> keys, int active) {
        return new ProviderTokenCipher(keys, active, jwt);
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
