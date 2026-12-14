-- 유료 구독(agrimate 플러스, SCRUM-129). 계약은 docs/subscription/subscription-contract.md.
-- 회원당 살아 있는 구독(PENDING·ACTIVE·PAST_DUE·REFUNDING)은 하나다. member.active_email처럼 살아 있을 때만 값을 갖는 생성 컬럼에 UNIQUE를 건다.
-- FAILED(첫 결제가 이루어지지 않음)와 EXPIRED는 다시 구독하는 것을 막지 않는다.
CREATE TABLE billing_method (
    id                  BIGINT        NOT NULL AUTO_INCREMENT,
    member_id           BIGINT        NOT NULL,
    customer_key        VARCHAR(64)   CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '결제사 구매자 식별자. 회원마다 하나의 무작위 값(빌링키를 다시 발급해도 같다)',
    billing_key_cipher  VARCHAR(1024) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '암호화한 빌링키(v<키 버전>:<nonce>:<암호문>). 발급 전과 삭제 뒤에는 NULL',
    card_issuer_code    VARCHAR(10)   NULL,
    card_last4          VARCHAR(4)    NULL COMMENT '결제사가 가려 보낸 카드 번호의 끝 4자리(가림 문자가 섞일 수 있다)',
    delete_requested_at DATETIME(6)   NULL COMMENT '결제사에서 빌링키를 지워야 하는 시각. deleted_at이 NULL이면 아직 지우지 못한 것',
    deleted_at          DATETIME(6)   NULL,
    delete_attempts     INT           NOT NULL DEFAULT 0 COMMENT '빌링키 삭제가 실패한 횟수. 상한에 이르면 더 시도하지 않는다',
    lease_until         DATETIME(6)   NULL COMMENT '삭제를 가져간 작업자의 임대 끝',
    created_at          DATETIME(6)   NOT NULL,
    updated_at          DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_billing_method_member FOREIGN KEY (member_id) REFERENCES member (id),
    INDEX idx_billing_method_member_id (member_id, id),
    INDEX idx_billing_method_delete_pending (deleted_at, delete_requested_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE subscription (
    id                   BIGINT      NOT NULL AUTO_INCREMENT,
    member_id            BIGINT      NOT NULL,
    plan_code            VARCHAR(40) NOT NULL,
    status               VARCHAR(20) NOT NULL COMMENT 'PENDING, ACTIVE, PAST_DUE, REFUNDING, EXPIRED, FAILED',
    billing_method_id    BIGINT      NULL,
    current_period_start DATETIME(6) NULL,
    current_period_end   DATETIME(6) NULL,
    benefit_until        DATETIME(6) NULL COMMENT '혜택 종료 시각. ACTIVE·PAST_DUE이고 이 시각 전일 때만 PLUS',
    next_billing_at      DATETIME(6) NULL COMMENT '해지 예약·종료면 NULL',
    cancel_scheduled     BOOLEAN     NOT NULL DEFAULT FALSE,
    billing_anchor_at    DATETIME(6) NULL COMMENT '기간 계산의 기준 시각. n번째 회차의 끝은 이 시각의 (n - billing_anchor_sequence)개월 뒤다',
    billing_anchor_sequence INT      NOT NULL DEFAULT 0 COMMENT '기준 시각(billing_anchor_at) 앞의 회차 수. 밀린 회차를 건너뛰면 기준이 바뀐다',
    retry_count          INT         NOT NULL DEFAULT 0 COMMENT '갱신 결제 재시도가 거절된 횟수',
    past_due_since       DATETIME(6) NULL COMMENT '갱신 결제가 처음 실패한 시각(PAST_DUE일 때)',
    lease_until          DATETIME(6) NULL COMMENT '주기 처리가 가져간 임대 끝',
    end_reason           VARCHAR(30) NULL COMMENT 'FIRST_PAYMENT_FAILED, REFUNDED, WITHDRAWN, CANCELED, PAYMENT_FAILED',
    ended_at             DATETIME(6) NULL,
    live_member_id       BIGINT GENERATED ALWAYS AS (CASE WHEN status IN ('PENDING', 'ACTIVE', 'PAST_DUE', 'REFUNDING') THEN member_id END) STORED,
    created_at           DATETIME(6) NOT NULL,
    updated_at           DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_subscription_live_member UNIQUE (live_member_id),
    CONSTRAINT fk_subscription_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT fk_subscription_billing_method FOREIGN KEY (billing_method_id) REFERENCES billing_method (id),
    CONSTRAINT ck_subscription_status CHECK (status IN ('PENDING', 'ACTIVE', 'PAST_DUE', 'REFUNDING', 'EXPIRED', 'FAILED')),
    CONSTRAINT ck_subscription_end_reason
        CHECK (end_reason IS NULL OR end_reason IN ('FIRST_PAYMENT_FAILED', 'REFUNDED', 'WITHDRAWN', 'CANCELED', 'PAYMENT_FAILED')),
    CONSTRAINT ck_subscription_retry_count CHECK (retry_count >= 0),
    INDEX idx_subscription_member_id (member_id, id),
    INDEX idx_subscription_status_next_billing_at (status, next_billing_at),
    INDEX idx_subscription_status_period_end (status, cancel_scheduled, current_period_end)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE subscription_payment (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    subscription_id     BIGINT       NOT NULL,
    sequence_no         INT          NOT NULL COMMENT '회차(첫 결제 1)',
    attempt_no          INT          NOT NULL COMMENT '그 회차의 몇 번째 결제 시도인지(1부터)',
    order_no            VARCHAR(64)  CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '결제사 주문 번호(시도마다 다르다). 승인 멱등키로도 쓴다',
    amount              INT          NOT NULL COMMENT '원(KRW)',
    status              VARCHAR(20)  NOT NULL COMMENT 'REQUESTED, SUCCEEDED, FAILED, UNKNOWN, REFUNDED',
    payment_key         VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_code        VARCHAR(100) NULL COMMENT '결제사의 마지막 거절 코드(승인 또는 환불)',
    failure_kind        VARCHAR(20)  NULL COMMENT '회원 탓이 아닌 실패: MERCHANT(가맹점·모르는 코드), UNCONFIRMED(원인 모름). 결제 내역에서 뺀다',
    requested_at        DATETIME(6)  NOT NULL,
    approved_at         DATETIME(6)  NULL,
    paid_hold_until     DATETIME(6)  NULL COMMENT '무료 한도를 넘는 호출이 진행 중이라는 표시. 이 시각 전에는 환불하지 않는다',
    paid_used_at        DATETIME(6)  NULL COMMENT '유료분을 마지막으로 쓴 시각. 유예 중에 쓴 것은 갱신이 승인되면 새 결제로 옮겨 적는다',
    refund_requested_at DATETIME(6)  NULL,
    refund_attempts     INT          NOT NULL DEFAULT 0 COMMENT '자동 환불 취소를 보낸 횟수',
    refunded_at         DATETIME(6)  NULL,
    lease_until         DATETIME(6)  NULL COMMENT '결과 맞추기가 가져간 임대 끝',
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_subscription_payment_order_no UNIQUE (order_no),
    CONSTRAINT uk_subscription_payment_subscription_sequence UNIQUE (subscription_id, sequence_no, attempt_no),
    CONSTRAINT fk_subscription_payment_subscription FOREIGN KEY (subscription_id) REFERENCES subscription (id),
    CONSTRAINT ck_subscription_payment_status CHECK (status IN ('REQUESTED', 'SUCCEEDED', 'FAILED', 'UNKNOWN', 'REFUNDED')),
    CONSTRAINT ck_subscription_payment_amount CHECK (amount > 0),
    CONSTRAINT ck_subscription_payment_failure_kind CHECK (failure_kind IS NULL OR failure_kind IN ('MERCHANT', 'UNCONFIRMED')),
    INDEX idx_subscription_payment_status_requested_at (status, requested_at),
    INDEX idx_subscription_payment_status_refund_requested_at (status, refund_requested_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE subscription_consent (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    member_id     BIGINT      NOT NULL,
    terms_version VARCHAR(40) NOT NULL COMMENT '동의한 유료 약관 버전',
    agreed_at     DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_subscription_consent_member FOREIGN KEY (member_id) REFERENCES member (id),
    INDEX idx_subscription_consent_member_id (member_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
