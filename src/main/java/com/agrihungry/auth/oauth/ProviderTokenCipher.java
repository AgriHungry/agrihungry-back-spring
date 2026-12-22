package com.agrihungry.auth.oauth;

import com.agrihungry.auth.oauth.ProviderTokenCipherException.Reason;
import com.agrihungry.member.domain.SocialProvider;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 제공자 access token을 잠시 보관하려고 암호화한다(SCRUM-27 §10.2). {@code app.oauth.revocation.worker.enabled=true}일 때만
 * {@link ProviderRevocationWorkerConfig}가 검증한 키로 빈 하나를 만들고, M-16 캡처(암호화)와 작업자(복호화)가 같은 빈을 쓴다. 꺼져 있으면 빈이 없다.
 *
 * <p>AES-256-GCM, 호출마다 새 96비트 난수 nonce, 128비트 태그. 저장 형식은 {@code v<keyVersion>:<nonce>:<ciphertext+tag>}(둘 다 패딩 없는
 * Base64url). AAD는 {@code provider-revocation|<PROVIDER>|<memberId>|<keyVersion>}이라 다른 회원·제공자·버전으로 옮긴 암호문은 풀리지 않는다.
 *
 * <p>생성자 요구 사항(설정 연결은 후속):
 *
 * <ul>
 *   <li>{@code keys}: 키 버전(1 이상) → 정확히 32바이트 키. 비어 있으면 안 된다. 이전 버전 키는 남은 암호문을 풀 때만 쓴다(회전 스케줄러는 없다).
 *   <li>{@code activeKeyVersion}: 새로 암호화할 때 쓰는 버전. {@code keys}에 있어야 한다.
 *   <li>{@code jwtSecret}: JWT 서명 키({@code AuthProperties.Jwt#secretBytes()}). 어떤 폐기 키와도 같은 바이트면 거부한다. JWT 동작은 바꾸지 않는다.
 * </ul>
 *
 * 입력 배열은 복사해 쓰고 호출자의 배열은 바꾸지 않는다. 키·token·암호문은 {@code toString}·예외 메시지에 넣지 않는다.
 */
public final class ProviderTokenCipher {

    public static final int KEY_BYTES = 32;
    static final int MAX_KEY_VERSION = 999_999;
    static final int MAX_TOKEN_CHARS = 4096;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final Pattern ENVELOPE =
            Pattern.compile("v([1-9][0-9]{0,5}):([A-Za-z0-9_-]{16}):([A-Za-z0-9_-]{22,})");
    private static final int MAX_ENVELOPE_CHARS = 16 + MAX_TOKEN_CHARS * 2;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Map<Integer, SecretKey> keys;
    private final int activeKeyVersion;
    private final SecureRandom random = new SecureRandom();

    public ProviderTokenCipher(Map<Integer, byte[]> keys, int activeKeyVersion, byte[] jwtSecret) {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("provider token keys are required");
        }
        if (jwtSecret == null || jwtSecret.length == 0) {
            throw new IllegalArgumentException("jwt secret is required for key separation check");
        }
        byte[] jwt = jwtSecret.clone();
        Map<Integer, SecretKey> copied = new TreeMap<>();
        try {
            for (Map.Entry<Integer, byte[]> entry : keys.entrySet()) {
                Integer version = entry.getKey();
                if (version == null || version < 1 || version > MAX_KEY_VERSION) {
                    throw new IllegalArgumentException("provider token key version must be 1.." + MAX_KEY_VERSION);
                }
                byte[] key = entry.getValue() == null ? null : entry.getValue().clone();
                try {
                    if (key == null || key.length != KEY_BYTES) {
                        throw new IllegalArgumentException(
                                "provider token key v" + version + " must be " + KEY_BYTES + " bytes");
                    }
                    if (MessageDigest.isEqual(key, jwt)) {
                        throw new IllegalArgumentException(
                                "provider token key v" + version + " must differ from the jwt secret");
                    }
                    copied.put(version, new SecretKeySpec(key, "AES"));
                } finally {
                    if (key != null) {
                        Arrays.fill(key, (byte) 0);
                    }
                }
            }
        } finally {
            Arrays.fill(jwt, (byte) 0);
        }
        if (!copied.containsKey(activeKeyVersion)) {
            throw new IllegalArgumentException("active provider token key version is not configured");
        }
        this.keys = Map.copyOf(copied);
        this.activeKeyVersion = activeKeyVersion;
    }

    /** 활성 키로 암호화한다. 같은 입력이라도 결과는 매번 다르다. */
    public String encrypt(SocialProvider provider, long memberId, String accessToken) {
        requireBinding(provider, memberId);
        if (accessToken == null
                || accessToken.isBlank()
                || accessToken.length() > MAX_TOKEN_CHARS
                || !accessToken.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            throw new IllegalArgumentException("access token must be 1.." + MAX_TOKEN_CHARS + " visible ASCII chars");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] plain = accessToken.getBytes(StandardCharsets.US_ASCII);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKeyVersion), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(provider, memberId, activeKeyVersion));
            byte[] sealed = cipher.doFinal(plain);
            return "v" + activeKeyVersion + ":" + ENCODER.encodeToString(nonce) + ":" + ENCODER.encodeToString(sealed);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("provider token encryption unavailable");
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /**
     * 암호문을 같은 제공자·회원으로 푼다.
     *
     * @throws ProviderTokenCipherException 형식 오류·키 버전 없음·태그 실패
     */
    public String decrypt(SocialProvider provider, long memberId, String envelope) {
        requireBinding(provider, memberId);
        if (envelope == null || envelope.length() > MAX_ENVELOPE_CHARS) {
            throw new ProviderTokenCipherException(Reason.MALFORMED);
        }
        Matcher parts = ENVELOPE.matcher(envelope);
        if (!parts.matches()) {
            throw new ProviderTokenCipherException(Reason.MALFORMED);
        }
        int version = Integer.parseInt(parts.group(1));
        byte[] nonce;
        byte[] sealed;
        try {
            nonce = DECODER.decode(parts.group(2));
            sealed = DECODER.decode(parts.group(3));
        } catch (IllegalArgumentException e) {
            throw new ProviderTokenCipherException(Reason.MALFORMED);
        }
        if (nonce.length != NONCE_BYTES || sealed.length <= TAG_BYTES) {
            throw new ProviderTokenCipherException(Reason.MALFORMED);
        }
        SecretKey key = keys.get(version);
        if (key == null) {
            throw new ProviderTokenCipherException(Reason.KEY_UNAVAILABLE);
        }
        byte[] plain = null;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(provider, memberId, version));
            plain = cipher.doFinal(sealed);
            return new String(plain, StandardCharsets.US_ASCII);
        } catch (AEADBadTagException e) {
            throw new ProviderTokenCipherException(Reason.AUTHENTICATION_FAILED);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("provider token decryption unavailable");
        } finally {
            if (plain != null) {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    public int activeKeyVersion() {
        return activeKeyVersion;
    }

    /**
     * 봉투 형식({@code v<버전>:<nonce>:<암호문>}, 길이 상한)만 본다. 키·태그는 확인하지 않는다(복호화는 작업자만 한다). Redis에서 읽은 값을 outbox에 넘기기 전 형식
     * 점검용이다.
     */
    public static boolean isEnvelope(String envelope) {
        return envelope != null
                && envelope.length() <= MAX_ENVELOPE_CHARS
                && ENVELOPE.matcher(envelope).matches();
    }

    private static void requireBinding(SocialProvider provider, long memberId) {
        if (provider == null || memberId < 1) {
            throw new IllegalArgumentException("provider and positive member id are required");
        }
    }

    private static byte[] aad(SocialProvider provider, long memberId, int version) {
        return ("provider-revocation|" + provider.name() + "|" + memberId + "|" + version)
                .getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public String toString() {
        return "ProviderTokenCipher[activeKeyVersion=" + activeKeyVersion + ", keyVersions=" + keys.size() + "]";
    }
}
