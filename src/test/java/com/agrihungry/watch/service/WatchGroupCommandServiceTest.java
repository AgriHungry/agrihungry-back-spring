package com.agrihungry.watch.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import java.sql.SQLIntegrityConstraintViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/** 동시 요청의 유일 키 위반을 계약의 409 코드로 바꾸는 규칙(DB 없음). 실제 경합은 {@code WatchGroupApiIntegrationTest.concurrentRename}. */
class WatchGroupCommandServiceTest {

    @Test
    @DisplayName("그룹 이름 키는 WATCH_GROUP_NAME_DUPLICATED, 항목 키는 WATCH_ITEM_DUPLICATED, 그 밖의 키는 그대로 올린다")
    void duplicateKeyMapping() {
        assertThat(code(violation("Duplicate entry '1-a' for key 'watch_group.uk_watch_group_member_id_name'")))
                .isEqualTo(ErrorCode.WATCH_GROUP_NAME_DUPLICATED);
        assertThat(code(violation("Duplicate entry '1-31-1-2026-12-24' for key"
                        + " 'watch_item.uk_watch_item_group_id_region_id_item_id_ship_date'")))
                .isEqualTo(ErrorCode.WATCH_ITEM_DUPLICATED);
        DuplicateKeyException other = violation("Duplicate entry '1' for key 'watch_group.PRIMARY'");
        assertThat(WatchGroupCommandService.duplicate(other)).isSameAs(other);
    }

    private static ErrorCode code(DuplicateKeyException e) {
        RuntimeException mapped = WatchGroupCommandService.duplicate(e);
        assertThat(mapped).isInstanceOf(BusinessException.class);
        return ((BusinessException) mapped).getErrorCode();
    }

    private static DuplicateKeyException violation(String message) {
        return new DuplicateKeyException("insert", new SQLIntegrityConstraintViolationException(message));
    }
}
