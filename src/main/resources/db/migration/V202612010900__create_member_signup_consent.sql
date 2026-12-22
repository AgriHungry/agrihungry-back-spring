-- 이메일 가입 약관 동의 기록 (W07, SCRUM-21). 회원 생성과 같은 트랜잭션에서 회원당 1건 저장한다.
-- 최종 약관 문구·운영 정책 버전은 미확정이므로 버전 컬럼을 두지 않는다(확정 후 별도 마이그레이션으로 추가).
-- 필수 동의(terms, privacy)는 항상 1이어야 하므로 CHECK로 강제한다. accepted_at은 KST DATETIME(6).
CREATE TABLE member_signup_consent (
    member_id          BIGINT      NOT NULL,
    terms_accepted     TINYINT     NOT NULL COMMENT '서비스 이용약관 동의(필수, 항상 1)',
    privacy_accepted   TINYINT     NOT NULL COMMENT '개인정보 처리방침 동의(필수, 항상 1)',
    marketing_accepted TINYINT     NOT NULL COMMENT '마케팅 수신 동의(선택). 요청에 없으면 0',
    accepted_at        DATETIME(6) NOT NULL COMMENT '동의 시각(KST)',
    created_at         DATETIME(6) NOT NULL,
    updated_at         DATETIME(6) NOT NULL,
    PRIMARY KEY (member_id),
    CONSTRAINT fk_member_signup_consent_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT ck_member_signup_consent_required CHECK (terms_accepted = 1 AND privacy_accepted = 1),
    CONSTRAINT ck_member_signup_consent_marketing CHECK (marketing_accepted IN (0, 1))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
