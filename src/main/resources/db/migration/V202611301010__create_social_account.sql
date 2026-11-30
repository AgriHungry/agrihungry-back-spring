-- 소셜 로그인 계정 (W06, 35 API 명세 v2 §1 소셜, 11/24 결정: 제공자+subject 식별, 활성 계정 간 중복 연결 방지)
-- 같은 이메일이라도 이메일 계정과 자동 연결하지 않는다. 탈퇴 시 같은 트랜잭션에서 unlinked_at을 채워
-- (provider, subject) 유일성을 풀어 준다. subject는 제공자 고유 ID이므로 대소문자를 구분(utf8mb4_bin)한다.
CREATE TABLE social_account (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    member_id      BIGINT       NOT NULL,
    provider       VARCHAR(20)  NOT NULL COMMENT 'GOOGLE, NAVER',
    subject        VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '제공자별 고유 식별자(OIDC sub, 네이버 id)',
    provider_email VARCHAR(255) NULL COMMENT '제공자가 준 이메일. 검증 여부와 무관하게 참고용',
    unlinked_at    DATETIME(6)  NULL COMMENT '연결 해제(탈퇴) 시각',
    active_subject VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
        GENERATED ALWAYS AS (CASE WHEN unlinked_at IS NULL THEN subject END) STORED,
    created_at     DATETIME(6)  NOT NULL,
    updated_at     DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_social_account_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT uk_social_account_provider_active_subject UNIQUE (provider, active_subject),
    CONSTRAINT ck_social_account_provider CHECK (provider IN ('GOOGLE', 'NAVER')),
    INDEX idx_social_account_member_id (member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
