-- 탈퇴 회원 개인정보 정리(SCRUM-143, docs/db/member-withdrawal-purge.md). 정리를 마친 시각을 남긴다.
-- NULL = 아직 정리하지 않음. 기존 행은 모두 NULL이며 이 마이그레이션은 어떤 데이터도 지우거나 바꾸지 않는다.
-- NULL 허용 컬럼이므로 이 컬럼을 모르는 이전 앱의 INSERT·UPDATE도 그대로 동작한다.
ALTER TABLE member
    ADD COLUMN purged_at DATETIME(6) NULL COMMENT '탈퇴 뒤 개인정보를 지운 시각(KST). NULL이면 아직 지우지 않음',
    ADD INDEX idx_member_status_purged_at_withdrawn_at (status, purged_at, withdrawn_at);
