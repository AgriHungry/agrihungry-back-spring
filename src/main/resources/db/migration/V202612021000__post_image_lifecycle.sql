-- 게시글 이미지 수명주기 (W18, SCRUM-32, D11 작업 결정, 35 API 명세 v2 P-3·P-9·P-4·P-5)
--
-- 임시 업로드와 최종 첨부가 같은 post_image 행(같은 id)을 쓴다. 상태는 컬럼 조합으로만 정해진다.
--  * 임시: post_id·position NULL, expires_at = 업로드 + 24h, storage = PRIVATE, member_id = 업로더.
--  * 첨부: post_id·position NOT NULL, expires_at NULL.
-- 상태 전이(첨부·취소·해제·만료)는 행 FOR UPDATE 잠금 아래에서만 일어난다.
--
-- storage
--  * LEGACY_PUBLIC: 이 마이그레이션 이전 행. 공개 이미지 접두어(app.community.image-base-url) + object_key로 URL을 만드는 기존 동작을 유지한다.
--  * PRIVATE: 비공개 게시글 이미지 버킷 객체. API 경로(소유자 미리보기·첨부 공개 읽기)로만 제공한다.
-- member_id는 LEGACY_PUBLIC 행에 한해 NULL을 허용하며(기존 행·테스트 호환) 기존 행은 게시글 작성자로 채운다.
-- FK는 참조 동작 없이 둔다(CHECK에서 참조하기 위해, W15와 같은 규칙). post_id NULL 허용 변경 동안만 FK를 내렸다가 같은 이름으로 다시 건다.
ALTER TABLE post_image DROP FOREIGN KEY fk_post_image_post;

ALTER TABLE post_image
    MODIFY COLUMN post_id BIGINT NULL COMMENT '첨부된 게시글. 임시 업로드면 NULL',
    MODIFY COLUMN position TINYINT NULL COMMENT '게시글 내 순서 1~5. 임시 업로드면 NULL',
    ADD COLUMN member_id BIGINT NULL COMMENT '업로더(소유자). PRIVATE 행은 필수' AFTER post_id,
    ADD COLUMN storage VARCHAR(20) NOT NULL DEFAULT 'LEGACY_PUBLIC' COMMENT 'LEGACY_PUBLIC, PRIVATE' AFTER object_key,
    ADD COLUMN content_type VARCHAR(20) NULL COMMENT '업로드 시 시그니처로 판정한 형식. PRIVATE 행은 필수' AFTER storage,
    ADD COLUMN byte_size INT NULL COMMENT '객체 바이트 수. PRIVATE 행은 필수' AFTER content_type,
    ADD COLUMN expires_at DATETIME(6) NULL COMMENT '임시 업로드 만료 시각(KST). 첨부되면 NULL' AFTER position;

UPDATE post_image i JOIN post p ON p.id = i.post_id SET i.member_id = p.member_id WHERE i.member_id IS NULL;

ALTER TABLE post_image
    ADD CONSTRAINT fk_post_image_post FOREIGN KEY (post_id) REFERENCES post (id),
    ADD CONSTRAINT fk_post_image_member FOREIGN KEY (member_id) REFERENCES member (id),
    ADD CONSTRAINT ck_post_image_storage CHECK (storage IN ('LEGACY_PUBLIC', 'PRIVATE')),
    ADD CONSTRAINT ck_post_image_state CHECK (
        (post_id IS NOT NULL AND position IS NOT NULL AND expires_at IS NULL)
        OR (post_id IS NULL AND position IS NULL AND expires_at IS NOT NULL AND storage = 'PRIVATE')),
    -- NULL과의 비교(IN·>)는 UNKNOWN이고 CHECK는 UNKNOWN을 통과시키므로 IS NOT NULL을 명시한다.
    ADD CONSTRAINT ck_post_image_private CHECK (
        storage = 'LEGACY_PUBLIC'
        OR (member_id IS NOT NULL
            AND content_type IS NOT NULL
            AND content_type IN ('image/jpeg', 'image/png', 'image/webp')
            AND byte_size IS NOT NULL
            AND byte_size > 0)),
    ADD INDEX idx_post_image_expires_at (expires_at),
    ADD INDEX idx_post_image_member_id (member_id);

-- 비공개 버킷 객체 삭제 대기열. 상태 전이와 같은 트랜잭션에서 먼저 기록하고 R2 삭제는 커밋 뒤 작업자가 한다.
-- 작업자는 삭제 직전에 같은 object_key를 참조하는 post_image 행이 없는지 다시 확인하므로, 커밋 결과가 불확실해도 참조 중인 객체를 지우지 않는다.
-- UPLOAD_PENDING은 R2 업로드 전에 넣는 예약이다. 임시 행 INSERT와 같은 트랜잭션에서 지워지며(attempts = 0일 때만), 남아 있으면 업로드가 실패한 것이다.
CREATE TABLE post_image_cleanup (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    object_key      VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '비공개 게시글 이미지 버킷 객체 키',
    reason          VARCHAR(20)  NOT NULL COMMENT 'UPLOAD_PENDING, CANCELLED, DETACHED, EXPIRED',
    attempts        INT          NOT NULL COMMENT '작업자가 가져간 횟수. 0이면 아직 시도 전',
    next_attempt_at DATETIME(6)  NOT NULL COMMENT '다음 처리 가능 시각(KST). 가져갈 때 임대 시각으로 미룬다',
    last_error      VARCHAR(255) NULL COMMENT '마지막 실패 종류(예외 클래스명). 자격 증명·응답 본문은 넣지 않는다',
    created_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_post_image_cleanup_object_key UNIQUE (object_key),
    CONSTRAINT ck_post_image_cleanup_reason CHECK (reason IN ('UPLOAD_PENDING', 'CANCELLED', 'DETACHED', 'EXPIRED')),
    CONSTRAINT ck_post_image_cleanup_attempts CHECK (attempts >= 0),
    INDEX idx_post_image_cleanup_next_attempt_at (next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
