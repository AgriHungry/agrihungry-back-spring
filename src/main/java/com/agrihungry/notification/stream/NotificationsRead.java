package com.agrihungry.notification.stream;

/**
 * 읽음 처리(N-3·N-4)로 회원의 미읽음 수가 실제로 줄었을 때 발행한다. 트랜잭션 안에서 발행하면 구독자는 커밋 뒤에만 받고 롤백되면 받지 않는다. 트랜잭션 밖(N-4의 자동 커밋)에서는
 * 변경이 이미 커밋된 뒤라 바로 받는다.
 */
public record NotificationsRead(long recipientId) {}
