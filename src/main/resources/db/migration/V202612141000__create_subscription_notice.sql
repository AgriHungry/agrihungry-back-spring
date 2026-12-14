-- 구독 결제 실패 안내 메일(EXP-subscription 실험). 계약은 docs/subscription/subscription-contract.md 4.1.2.
-- 결제 결과를 적는 트랜잭션이 보낼 안내를 행으로 남기고, 주기 처리가 트랜잭션 밖에서 메일을 보낸 뒤 결과를 적는다.
-- 같은 구독·회차·종류의 안내는 하나뿐이다(두 번 만들지 않는다).
CREATE TABLE subscription_notice (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    subscription_id BIGINT      NOT NULL,
    sequence_no     INT         NOT NULL COMMENT '안내를 만든 회차(결제하지 못한 회차)',
    kind            VARCHAR(30) NOT NULL COMMENT 'PAYMENT_FAILED(갱신 결제가 처음 거절돼 PAST_DUE), ENDED_PAYMENT_FAILED(재시도까지 거절돼 종료)',
    status          VARCHAR(20) NOT NULL COMMENT 'PENDING, SENT, SKIPPED, FAILED',
    result_code     VARCHAR(30) NULL COMMENT '끝난 이유. SENT: ACCEPTED, OUTCOME_UNKNOWN. SKIPPED: MAIL_OFF, MEMBER_INACTIVE, STATE_CHANGED, STALE. FAILED: NOT_DELIVERED',
    attempts        INT         NOT NULL DEFAULT 0 COMMENT '전달되지 않은 것이 확실한 발송 실패 횟수',
    next_attempt_at DATETIME(6) NOT NULL COMMENT '이 시각부터 보낸다',
    lease_until     DATETIME(6) NULL COMMENT '발송을 가져간 작업자의 임대 끝',
    finished_at     DATETIME(6) NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_subscription_notice_subscription_sequence_kind UNIQUE (subscription_id, sequence_no, kind),
    CONSTRAINT fk_subscription_notice_subscription FOREIGN KEY (subscription_id) REFERENCES subscription (id),
    CONSTRAINT ck_subscription_notice_kind CHECK (kind IN ('PAYMENT_FAILED', 'ENDED_PAYMENT_FAILED')),
    CONSTRAINT ck_subscription_notice_status CHECK (status IN ('PENDING', 'SENT', 'SKIPPED', 'FAILED')),
    CONSTRAINT ck_subscription_notice_attempts CHECK (attempts >= 0),
    INDEX idx_subscription_notice_status_next_attempt_at (status, next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
