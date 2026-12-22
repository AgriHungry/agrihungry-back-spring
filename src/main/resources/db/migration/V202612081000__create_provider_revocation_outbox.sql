-- 제공자 연결 폐기(token revocation) outbox (SCRUM-27 §10.2·§10.3, docs/deployment/SCRUM-27-revocation-worker.md)
-- 탈퇴 트랜잭션이 행을 넣고(3단계, 아직 아무도 넣지 않는다) 작업자가 커밋 뒤 제공자 폐기를 부른다. 회원·제공자당 한 행.
-- token_ciphertext는 ProviderTokenCipher 봉투(v<keyVersion>:<nonce>:<ciphertext+tag>)이며 원문 token은 저장하지 않는다. 종결·NEEDS_REAUTH 행에는 없다.
-- subject는 social_account.subject와 같은 형식(utf8mb4_bin)으로 재가입 대조에만 쓴다. 로그에는 남기지 않는다.
-- token_issued_at(M-16 token 수령 시각) + 50분이 지나면 작업자가 상태와 무관하게 암호문을 먼저 지운다.
-- member FK는 두지 않는다(auth_session_cleanup과 같은 이유: 회원 행의 보관·파기와 무관하게 남는다).
CREATE TABLE provider_revocation_outbox (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    member_id        BIGINT        NOT NULL COMMENT '탈퇴한 회원',
    provider         VARCHAR(20)   NOT NULL COMMENT 'GOOGLE, NAVER',
    subject          VARCHAR(255)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '제공자 고유 식별자. 재가입 대조용',
    token_ciphertext VARCHAR(8208) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '암호화한 access token. 종결·NEEDS_REAUTH·만료 시 NULL',
    key_version      INT           NULL COMMENT '암호문의 키 버전. 암호문과 함께 지운다(회전 시 남은 행 확인용)',
    token_issued_at  DATETIME(6)   NULL COMMENT 'M-16 token 수령 시각(KST). NEEDS_REAUTH는 NULL',
    status           VARCHAR(20)   NOT NULL COMMENT 'PENDING, IN_FLIGHT, DONE, TERMINAL, HELD_REJOINED, NEEDS_REAUTH',
    attempts         INT           NOT NULL COMMENT '작업자가 가져간 횟수(임대 회수 포함)',
    next_attempt_at  DATETIME(6)   NULL COMMENT 'PENDING의 다음 처리 가능 시각(KST). 그 밖의 상태는 NULL',
    lease_until      DATETIME(6)   NULL COMMENT 'IN_FLIGHT 임대 만료 시각(KST). 그 밖의 상태는 NULL',
    claim_token      BINARY(16)    NULL COMMENT '임대마다 새 난수. 결과 기록은 이 값이 같을 때만 반영한다',
    last_error       VARCHAR(40)   NULL COMMENT '고정 분류값만(RETRYABLE, UNCONFIRMED, CONFIG, KEY_UNAVAILABLE, ...)',
    created_at       DATETIME(6)   NOT NULL,
    updated_at       DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_provider_revocation_outbox_member_provider UNIQUE (member_id, provider),
    CONSTRAINT ck_provider_revocation_outbox_provider CHECK (provider IN ('GOOGLE', 'NAVER')),
    CONSTRAINT ck_provider_revocation_outbox_status
        CHECK (status IN ('PENDING', 'IN_FLIGHT', 'DONE', 'TERMINAL', 'HELD_REJOINED', 'NEEDS_REAUTH')),
    CONSTRAINT ck_provider_revocation_outbox_attempts CHECK (attempts >= 0),
    -- 암호문은 시도 중이거나 수동 검토 중인 행에만 있고, 키 버전은 암호문과 함께 있다.
    CONSTRAINT ck_provider_revocation_outbox_ciphertext
        CHECK (token_ciphertext IS NULL OR status IN ('PENDING', 'IN_FLIGHT', 'HELD_REJOINED')),
    CONSTRAINT ck_provider_revocation_outbox_key_version CHECK ((token_ciphertext IS NULL) = (key_version IS NULL)),
    -- 호출할 수 있는 행은 암호문과 수령 시각이 있다. NEEDS_REAUTH는 둘 다 없다.
    CONSTRAINT ck_provider_revocation_outbox_callable
        CHECK (status NOT IN ('PENDING', 'IN_FLIGHT') OR (token_ciphertext IS NOT NULL AND token_issued_at IS NOT NULL)),
    CONSTRAINT ck_provider_revocation_outbox_needs_reauth
        CHECK (status <> 'NEEDS_REAUTH' OR (token_ciphertext IS NULL AND token_issued_at IS NULL)),
    CONSTRAINT ck_provider_revocation_outbox_schedule CHECK ((status = 'PENDING') = (next_attempt_at IS NOT NULL)),
    CONSTRAINT ck_provider_revocation_outbox_lease
        CHECK ((status = 'IN_FLIGHT') = (lease_until IS NOT NULL AND claim_token IS NOT NULL)),
    INDEX idx_provider_revocation_outbox_provider_subject_status (provider, subject, status),
    INDEX idx_provider_revocation_outbox_status_next_attempt_at (status, next_attempt_at),
    INDEX idx_provider_revocation_outbox_status_lease_until (status, lease_until),
    INDEX idx_provider_revocation_outbox_token_issued_at (token_issued_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
