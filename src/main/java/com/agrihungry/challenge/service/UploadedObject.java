package com.agrihungry.challenge.service;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 트랜잭션 밖에서 먼저 올린 객체의 보상 처리({@code ProfileImageService}와 같은 규칙). 트랜잭션 본문이 끝나기 전에 실패하면(롤백 확정) 올린 객체를 지운다. 본문을 마친 뒤 커밋 단계에서
 * 실패하면 커밋 여부를 알 수 없으므로 DB가 가리킬 수도 있는 객체를 지우지 않고 고아 후보로 로그만 남긴다(참조 중인 객체 삭제보다 고아가 안전하다).
 */
@Slf4j
final class UploadedObject {

    private UploadedObject() {}

    static <T> T commitOrDiscard(TransactionTemplate tx, String key, Runnable deleteUploaded, Supplier<T> work) {
        AtomicBoolean bodyCompleted = new AtomicBoolean();
        try {
            return tx.execute(status -> {
                T result = work.get();
                bodyCompleted.set(true);
                return result;
            });
        } catch (RuntimeException | Error e) {
            if (key != null) {
                if (bodyCompleted.get()) {
                    log.warn("challenge image commit outcome unknown; keeping uploaded object. key={}", key);
                } else {
                    try {
                        deleteUploaded.run();
                    } catch (RuntimeException deleteFailure) {
                        e.addSuppressed(deleteFailure);
                        log.warn("orphan challenge image after rollback. key={}", key, deleteFailure);
                    }
                }
            }
            throw e;
        }
    }
}
