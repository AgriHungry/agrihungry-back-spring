-- SCRUM-79 격리 복원 점검용 합성 예제 데이터. 일회용 CI 원본 DB에만 넣는다(scripts/ci/restore-check.sh source).
-- 실제 회원·자격 증명이 아니다. password_hash는 해시가 아닌 자리표시 문자열이고 이메일은 예약 도메인(.invalid)이다.
-- id를 고정해 점검 스크립트가 특정 행을 확인한다. 새 마이그레이션이 테이블을 추가하면 여기에 행을 추가한다(없으면 UNKNOWN으로 표시된다).

INSERT INTO member (id, email, email_verified_at, password_hash, nickname, bio, role, status, auth_version, withdrawn_at, created_at, updated_at)
VALUES
    (101, 'restore-active@example.invalid', '2026-01-01 09:00:00.000001', 'synthetic-not-a-hash', '복원회원', '합성 자기소개', 'USER', 'ACTIVE', 3, NULL, '2026-01-01 09:00:00.123456', '2026-01-01 09:00:00.123456'),
    (102, 'restore-other@example.invalid', NULL, NULL, '두번째회원', NULL, 'ADMIN', 'ACTIVE', 0, NULL, '2026-01-01 09:01:00.000000', '2026-01-01 09:01:00.000000'),
    -- 탈퇴 행은 활성 회원과 같은 이메일·닉네임을 가질 수 있다(생성 컬럼 UNIQUE).
    (103, 'restore-active@example.invalid', NULL, NULL, '복원회원', NULL, 'USER', 'WITHDRAWN', 1, '2026-01-01 08:00:00.000000', '2025-12-31 23:59:59.999999', '2026-01-01 08:00:00.000000');

INSERT INTO member_signup_consent (member_id, terms_accepted, privacy_accepted, marketing_accepted, accepted_at, created_at, updated_at)
VALUES (101, 1, 1, 0, '2026-01-01 09:00:00.000000', '2026-01-01 09:00:00.000000', '2026-01-01 09:00:00.000000');

INSERT INTO social_account (id, member_id, provider, subject, provider_email, unlinked_at, created_at, updated_at)
VALUES (151, 101, 'GOOGLE', 'SyntheticSubject-AbC', NULL, NULL, '2026-01-01 09:00:00.000000', '2026-01-01 09:00:00.000000');

INSERT INTO post (id, member_id, category, item_id, title, content, edited_at, deleted_at, created_at, updated_at)
VALUES (201, 101, 'FREE', NULL, '복원 점검 게시글 🥬', 'It''s "quoted" \\ backslash\n둘째 줄', NULL, NULL, '2026-01-02 03:04:05.123456', '2026-01-02 03:04:05.123456');

-- 302는 이미 만료된 임시 업로드다(복원본에서 정리 작업자를 꺼야 하는 형태).
INSERT INTO post_image (id, post_id, member_id, object_key, storage, content_type, byte_size, position, expires_at, created_at)
VALUES
    (301, 201, 101, 'synthetic/Legacy-A.png', 'LEGACY_PUBLIC', NULL, NULL, 1, NULL, '2026-01-02 03:04:05.000000'),
    (302, NULL, 101, 'synthetic/private-temp.png', 'PRIVATE', 'image/png', 123, NULL, '2026-01-03 03:04:05.000000', '2026-01-02 03:04:05.000000');

INSERT INTO post_image_cleanup (id, object_key, reason, attempts, next_attempt_at, last_error, created_at)
VALUES (401, 'synthetic/cancelled.png', 'CANCELLED', 0, '2026-01-02 03:04:05.000000', NULL, '2026-01-02 03:04:05.000000');

INSERT INTO profile_image_cleanup (id, member_id, object_key, attempts, next_attempt_at, last_error, created_at)
VALUES (451, 101, 'profile-images/101/synthetic-previous.png', 1, '2026-01-02 03:04:05.000000', 'ImageStorageException', '2026-01-02 03:04:05.000000');

INSERT INTO comment (id, post_id, member_id, content, deleted_at, created_at, updated_at)
VALUES
    (501, 201, 102, '합성 댓글', NULL, '2026-01-02 04:00:00.000000', '2026-01-02 04:00:00.000000'),
    (502, 201, 101, '삭제된 합성 댓글', '2026-01-02 05:00:00.000000', '2026-01-02 04:30:00.000000', '2026-01-02 05:00:00.000000');

INSERT INTO comment_mention (id, comment_id, mentioned_member_id, created_at)
VALUES (601, 501, 101, '2026-01-02 04:00:00.000000');

INSERT INTO post_like (id, post_id, member_id, created_at)
VALUES (701, 201, 102, '2026-01-02 04:00:00.000000');

INSERT INTO post_daily_view (id, post_id, view_date, member_id, guest_hash, created_at)
VALUES
    (801, 201, '2026-01-02', 102, NULL, '2026-01-02 04:00:00.000000'),
    (802, 201, '2026-01-02', NULL, UNHEX('00275C0A0D1A2280FF000102030405060708090A0B0C0D0E0F10FDFEFF5C2700'), '2026-01-02 04:00:00.000000');

INSERT INTO follow (id, follower_id, following_id, created_at, updated_at)
VALUES (901, 102, 101, '2026-01-02 04:00:00.000000', '2026-01-02 04:00:00.000000');

INSERT INTO notification (id, recipient_id, actor_id, type, source_type, source_id, post_id, comment_id, read_at, created_at, updated_at)
VALUES (1001, 101, 102, 'COMMENT', 'COMMENT', 501, 201, 501, NULL, '2026-01-02 04:00:00.000000', '2026-01-02 04:00:00.000000');

-- 지역 초기 행(V202612051000)과 겹치지 않는 합성 코드를 쓴다.
INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)
VALUES (11, '9311', '합성지역', 1, '2026-01-01 00:00:00.000000', '2026-01-01 00:00:00.000000');

INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name, variety_name, grade_name, active, created_at, updated_at)
VALUES (21, '200', '211', '03', '04', '1포기', '배추', '가을', '상품', 1, '2026-01-01 00:00:00.000000', '2026-01-01 00:00:00.000000');

INSERT INTO price_source_market (id, region_id, market_code, market_code_status, source_market_name, first_observed_date, last_observed_date, created_at, updated_at)
VALUES
    (31, 11, '0001', 'CONFIRMED', '합성시장', '2026-01-02', '2026-01-02', '2026-01-02 00:00:00.000000', '2026-01-02 00:00:00.000000'),
    (32, 11, NULL, 'UNKNOWN', '합성시장 ', NULL, NULL, '2026-01-02 00:00:00.000000', '2026-01-02 00:00:00.000000');

INSERT INTO price_daily_actual (id, region_id, item_id, price_date, status, price, valid_market_count, missing_market_count, calc_rule_version, collection_ref, created_at, updated_at)
VALUES (41, 11, 21, '2026-01-02', 'TRADED', 1234.5678, 1, 0, 'synthetic-v1', NULL, '2026-01-02 06:00:00.000000', '2026-01-02 06:00:00.000000');

INSERT INTO price_daily_actual_market (daily_actual_id, source_market_id, region_id, created_at)
VALUES (41, 31, 11, '2026-01-02 06:00:00.000000');

INSERT INTO price_prediction_batch (id, batch_key, base_date, model_version, status, generated_at, created_at, updated_at)
VALUES (51, 'synthetic-batch-1', '2026-01-02', 'synthetic-model', 'SUCCEEDED', '2026-01-02 07:00:00.000000', '2026-01-02 07:00:00.000000', '2026-01-02 07:00:00.000000');

INSERT INTO price_prediction_result (id, batch_id, item_id, region_id, target_date, prediction_interval, predicted_price, lower_bound, upper_bound, created_at)
VALUES (61, 51, 21, 11, '2026-01-03', 'SYNTHETIC', 1300.0001, NULL, NULL, '2026-01-02 07:00:00.000000');
