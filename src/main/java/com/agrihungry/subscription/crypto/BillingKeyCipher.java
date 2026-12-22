package com.agrihungry.subscription.crypto;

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
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 빌링키 저장 암호화. 제공자 token 보관({@code ProviderTokenCipher})과 같은 방식이다: AES-256-GCM, 호출마다 새 96비트 nonce, 저장 형식 {@code
 * v<키 버전>:<nonce>:<암호문+태그>}. AAD에 회원 ID와 키 버전을 넣어 다른 회원의 행으로 옮긴 암호문은 풀리지 않는다. 키는 JWT 서명 키와 달라야 한다. 키·빌링키·암호문은
 * {@code toString}·예외 메시지에 넣지 않는다.
 */
public final class BillingKeyCipher {

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MAX_BILLING_KEY_CHARS = 400;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final Pattern ENVELOPE =
            Pattern.compile("v([1-9][0-9]{0,5}):([A-Za-z0-9_-]{16}):([A-Za-z0-9_-]{22,})");
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final Map<Integer, SecretKey> keys;
    private final int activeKeyVersion;
    private final SecureRandom random = new SecureRandom();

    public BillingKeyCipher(Map<Integer, byte[]> keys, int activeKeyVersion, byte[] jwtSecret) {
        if (keys == null || !keys.containsKey(activeKeyVersion)) {
            throw new IllegalArgumentException("active billing key encryption version is not configured");
        }
        Map<Integer, SecretKey> copied = new TreeMap<>();
        keys.forEach((version, key) -> {
            if (key == null || key.length != KEY_BYTES) {
                throw new IllegalArgumentException("key v" + version + " must be " + KEY_BYTES + " bytes");
            }
            if (MessageDigest.isEqual(key, jwtSecret)) {
                throw new IllegalArgumentException("key v" + version + " must differ from the jwt secret");
            }
            copied.put(version, new SecretKeySpec(key, "AES"));
        });
        this.keys = Map.copyOf(copied);
        this.activeKeyVersion = activeKeyVersion;
    }

    public String encrypt(long memberId, String billingKey) {
        if (billingKey == null || billingKey.isBlank() || billingKey.length() > MAX_BILLING_KEY_CHARS) {
            throw new IllegalArgumentException("billing key must be 1.." + MAX_BILLING_KEY_CHARS + " chars");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] plain = billingKey.getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKeyVersion), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(memberId, activeKeyVersion));
            return "v" + activeKeyVersion + ":" + ENCODER.encodeToString(nonce) + ":"
                    + ENCODER.encodeToString(cipher.doFinal(plain));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("billing key encryption unavailable");
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /** @throws IllegalStateException 형식 오류·키 버전 없음·태그 실패 */
    public String decrypt(long memberId, String envelope) {
        Matcher parts = ENVELOPE.matcher(envelope == null ? "" : envelope);
        if (!parts.matches()) {
            throw new IllegalStateException("billing key envelope is malformed");
        }
        int version = Integer.parseInt(parts.group(1));
        SecretKey key = keys.get(version);
        if (key == null) {
            throw new IllegalStateException("billing key encryption version is not configured");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, DECODER.decode(parts.group(2))));
            cipher.updateAAD(aad(memberId, version));
            return new String(cipher.doFinal(DECODER.decode(parts.group(3))), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("billing key decryption failed");
        }
    }

    private static byte[] aad(long memberId, int version) {
        return ("subscription-billing-key|" + memberId + "|" + version).getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public String toString() {
        return "BillingKeyCipher[activeKeyVersion=" + activeKeyVersion + "]";
    }
}
