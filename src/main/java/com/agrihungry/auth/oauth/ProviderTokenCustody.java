package com.agrihungry.auth.oauth;

import java.time.Instant;
import java.util.Objects;

/**
 * 폐기용으로 보관하는 제공자 access token의 암호문과 서버 수령 시각(SCRUM-27 §10.2, 3단계). M-16이 같은 회원의 활성 연결과 식별자가 일치한 뒤에만 만들고, Redis 확인
 * 기록 → 증명 → M-6 탈퇴 트랜잭션(outbox {@code PENDING})으로 옮긴다. 원문 token은 담지 않는다.
 *
 * @param ciphertext {@link ProviderTokenCipher#encrypt}의 봉투(같은 회원·제공자 AAD)
 * @param tokenReceivedAt M-16이 코드 교환을 시작하기 직전의 서버 시각. 실제 수령보다 늦지 않으므로 보관 상한(수령 + 50분)을 늘리지 않는다. 옮기는 동안 바뀌지 않는다
 */
public record ProviderTokenCustody(String ciphertext, Instant tokenReceivedAt) {

    public ProviderTokenCustody {
        Objects.requireNonNull(ciphertext, "ciphertext");
        Objects.requireNonNull(tokenReceivedAt, "tokenReceivedAt");
    }

    /** 암호문·시각을 남기지 않는다. */
    @Override
    public String toString() {
        return "ProviderTokenCustody[]";
    }
}
