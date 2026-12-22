-- 가입 동의 문서 묶음 버전 기록 (SCRUM-21, Notion D02).
-- 가입 화면이 실제로 보여 준 문서 버전 중 서버가 승인 버전으로 확인한 값만 저장한다.
-- NULL = 버전 확인 불가. 기존 행과 버전을 보내지 않은 가입은 NULL로 남긴다.
-- DEFAULT를 두지 않고 기존 행을 UPDATE하지 않는다(어떤 버전도 소급하지 않는다).
-- NULL 허용 컬럼이므로 이 컬럼을 모르는 이전 앱의 INSERT도 그대로 동작한다.
ALTER TABLE member_signup_consent
    ADD COLUMN document_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '확인된 가입 문서 묶음 버전. NULL은 확인 불가' AFTER marketing_accepted;
