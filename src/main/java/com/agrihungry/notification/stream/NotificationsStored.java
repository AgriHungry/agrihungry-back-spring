package com.agrihungry.notification.stream;

import java.util.List;

/** 알림 행을 INSERT한 트랜잭션 안에서 발행한다. 구독자는 커밋 뒤에만 받으며 롤백되면 받지 않는다. */
public record NotificationsStored(List<Long> recipientIds) {

    public NotificationsStored {
        recipientIds = List.copyOf(recipientIds);
    }
}
