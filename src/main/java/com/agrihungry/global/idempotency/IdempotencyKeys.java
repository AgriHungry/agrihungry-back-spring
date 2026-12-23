package com.agrihungry.global.idempotency;

import com.agrihungry.global.exception.InvalidRequestException;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;

/** 새 글·새 댓글의 중복 저장 방지 헤더(SCRUM-176). 헤더는 선택이며 없으면({@code null}) 아무것도 달라지지 않는다. */
public final class IdempotencyKeys {

    public static final String HEADER = "Idempotency-Key";

    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private IdempotencyKeys() {}

    /** 헤더가 없으면 {@code null}. 1~64자의 {@code [A-Za-z0-9_-]}가 아니면 400 {@code INVALID_INPUT}. */
    public static String parse(String header) {
        if (header != null && !FORMAT.matcher(header).matches()) {
            throw new InvalidRequestException(HEADER, HEADER + "는 1~64자의 영문, 숫자, '_', '-'만 쓸 수 있습니다.");
        }
        return header;
    }

    /**
     * 같은 키의 두 요청이 겹치면 늦은 쪽의 INSERT가 유일 키 위반으로 실패하고 그 트랜잭션은 롤백된다. 그때 한 번 더 실행하면 새 트랜잭션이 먼저 커밋된 행을 찾아 돌려준다.
     * 같은 트랜잭션 안에서 다시 읽으면 REPEATABLE READ 스냅샷 때문에 그 행이 보이지 않는다. 따라서 {@code create}는 트랜잭션 경계 <b>밖에서</b> 넘긴다.
     */
    public static <T> T retryOnDuplicate(String key, Supplier<T> create) {
        try {
            return create.get();
        } catch (DuplicateKeyException e) {
            if (key == null) {
                throw e;
            }
            return create.get();
        }
    }
}
