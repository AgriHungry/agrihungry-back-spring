package com.agrihungry.global.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agrihungry.global.exception.InvalidRequestException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class IdempotencyKeysTest {

    @Test
    @DisplayName("헤더가 없으면 null, 1~64자의 영문·숫자·_·-만 받는다")
    void parse() {
        assertThat(IdempotencyKeys.parse(null)).isNull();
        for (String ok : List.of("a", "A-z_0-9", "123e4567-e89b-12d3-a456-426614174000", "k".repeat(64))) {
            assertThat(IdempotencyKeys.parse(ok)).isEqualTo(ok);
        }
        for (String bad : List.of("", " ", "k".repeat(65), "a b", "a.b", "a,b", "a/b", "키", "a\n")) {
            assertThatThrownBy(() -> IdempotencyKeys.parse(bad))
                    .isInstanceOfSatisfying(
                            InvalidRequestException.class,
                            e -> assertThat(e.getErrors())
                                    .singleElement()
                                    .satisfies(
                                            error -> assertThat(error.field()).isEqualTo("Idempotency-Key")));
        }
    }

    @Test
    @DisplayName("키가 있을 때만 유일 키 위반 뒤 한 번 더 실행하고, 두 번째 위반은 그대로 던진다")
    void retryOnDuplicate() {
        AtomicInteger calls = new AtomicInteger();
        String result = IdempotencyKeys.retryOnDuplicate("k", () -> {
            if (calls.incrementAndGet() == 1) {
                throw new DuplicateKeyException("dup");
            }
            return "replayed";
        });
        assertThat(result).isEqualTo("replayed");
        assertThat(calls).hasValue(2);

        for (String key : new String[] {null, "k"}) {
            AtomicInteger attempts = new AtomicInteger();
            assertThatThrownBy(() -> IdempotencyKeys.retryOnDuplicate(key, () -> {
                        attempts.incrementAndGet();
                        throw new DuplicateKeyException("dup");
                    }))
                    .isInstanceOf(DuplicateKeyException.class);
            assertThat(attempts).hasValue(key == null ? 1 : 2);
        }
    }
}
