-- 커뮤니티 게시글·이미지·댓글·멘션·좋아요·일별 조회 (W15, SCRUM-29 초안, 35 API 명세 v2 P-1~P-9, R-1~R-3, 41-6 DB 네이밍)
-- W06 member(V202611301000)에 의존한다. W07(V202612010900)이 먼저 병합된다고 가정하며 순서는 docs/db/community.md 참고.
--
-- 삭제 정책(D25 보관 기간 미확정):
--  * 모든 FK는 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE·SET NULL로 회원·게시글 데이터가 조용히 사라지지 않는다.
--    (MySQL은 참조 동작이 있는 FK 컬럼에 CHECK를 허용하지 않으므로 member_id 검사를 위해서도 기본 동작을 유지한다.)
--  * 게시글·댓글 삭제는 deleted_at을 채우는 soft delete이며 원본 행·내용은 그대로 보존한다.
--    API는 삭제된 게시글을 404로 숨기고, 삭제된 댓글만 작성자·내용을 null로 내린다.
--  * 탈퇴(soft)한 회원의 member_id는 그대로 유지되어 소유 관계가 끊기지 않는다.
-- 시간 컬럼은 KST DATETIME(6)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).
-- 개수(좋아요·댓글·조회)는 비정규화 컬럼 없이 관계 행을 COUNT해서 구한다.

CREATE TABLE post (
    id         BIGINT        NOT NULL AUTO_INCREMENT,
    member_id  BIGINT        NOT NULL COMMENT '작성자. 탈퇴(soft) 후에도 유지되는 소유 관계',
    category   VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'FREE, PEST, CROP. 대소문자 구분(정확히 대문자만)',
    item_id    BIGINT        NULL COMMENT '품목 논리 참조. W26 품목 카탈로그 계약 확정 전이므로 FK 없음',
    title      VARCHAR(100)  NOT NULL COMMENT '유니코드 코드포인트 최대 100자',
    content    VARCHAR(5000) NOT NULL COMMENT '유니코드 코드포인트 최대 5000자. 줄바꿈은 API(W16)가 LF로 정규화한 뒤 저장',
    edited_at  DATETIME(6)   NULL COMMENT 'P-5 PATCH로 수정 가능한 값(제목·내용·카테고리·품목·첨부)이 바뀐 마지막 시각. NULL이면 수정되지 않음(수정 여부의 유일한 기준)',
    deleted_at DATETIME(6)   NULL COMMENT 'soft delete 시각. NULL이면 노출 대상',
    created_at DATETIME(6)   NOT NULL,
    updated_at DATETIME(6)   NOT NULL COMMENT '행 변경 시각(삭제 등 포함). 수정 여부 판단에 쓰지 않는다',
    PRIMARY KEY (id),
    CONSTRAINT fk_post_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT ck_post_category CHECK (category IN ('FREE', 'PEST', 'CROP')),
    CONSTRAINT ck_post_edited_at CHECK (edited_at IS NULL OR edited_at >= created_at),
    CONSTRAINT ck_post_deleted_at CHECK (deleted_at IS NULL OR deleted_at >= created_at),
    INDEX idx_post_created_at_id (created_at, id),
    INDEX idx_post_category_created_at_id (category, created_at, id),
    INDEX idx_post_item_id_created_at_id (item_id, created_at, id),
    INDEX idx_post_member_id_created_at_id (member_id, created_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 최종 첨부 이미지만 저장한다. 임시 업로드 메타데이터·용량·MIME·정리는 W18(D11) 소관이다.
-- id는 임시 핸들이 최종 첨부가 될 때 바뀌지 않는 안정 식별자다. object_key는 R2 최종 객체 키(대소문자 구분).
CREATE TABLE post_image (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    post_id    BIGINT       NOT NULL,
    object_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '최종 객체 키. 한 객체는 한 첨부에만 연결',
    position   TINYINT      NOT NULL COMMENT '게시글 내 순서 1~5',
    created_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_post_image_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT uk_post_image_post_position UNIQUE (post_id, position),
    CONSTRAINT uk_post_image_object_key UNIQUE (object_key),
    CONSTRAINT ck_post_image_position CHECK (position BETWEEN 1 AND 5)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 삭제 댓글도 행·내용을 보존한다. API는 deleted_at이 있으면 작성자·내용을 null로 내리고 댓글 수에는 deleted_at IS NULL만 센다.
CREATE TABLE comment (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    post_id    BIGINT       NOT NULL,
    member_id  BIGINT       NOT NULL COMMENT '작성자. 탈퇴(soft) 후에도 유지',
    content    VARCHAR(500) NOT NULL COMMENT '유니코드 코드포인트 최대 500자',
    deleted_at DATETIME(6)  NULL COMMENT 'soft delete 시각. NULL이면 노출 대상',
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_comment_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_comment_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT ck_comment_deleted_at CHECK (deleted_at IS NULL OR deleted_at >= created_at),
    INDEX idx_comment_post_id_created_at_id (post_id, created_at, id),
    INDEX idx_comment_post_id_deleted_at (post_id, deleted_at),
    INDEX idx_comment_member_id (member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 댓글 멘션 관계. API가 받은 멘션 ID를 저장할 뿐 알림 발송은 하지 않는다.
CREATE TABLE comment_mention (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    comment_id          BIGINT      NOT NULL,
    mentioned_member_id BIGINT      NOT NULL,
    created_at          DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_comment_mention_comment FOREIGN KEY (comment_id) REFERENCES comment (id),
    CONSTRAINT fk_comment_mention_member FOREIGN KEY (mentioned_member_id) REFERENCES member (id),
    CONSTRAINT uk_comment_mention_comment_member UNIQUE (comment_id, mentioned_member_id),
    INDEX idx_comment_mention_member_id (mentioned_member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

CREATE TABLE post_like (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    post_id    BIGINT      NOT NULL,
    member_id  BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_post_like_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_post_like_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT uk_post_like_post_member UNIQUE (post_id, member_id),
    INDEX idx_post_like_member_id (member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 게시글 일별 조회 기록(조회수 = 행 수). view_date는 애플리케이션이 계산한 KST 날짜이며 DB 시간대·DEFAULT에 의존하지 않는다.
-- 조회자는 회원(member_id) 또는 비회원(guest_hash) 중 정확히 하나다. 원본 쿠키·IP는 저장하지 않고 정규화·해시한 32바이트 값만 저장한다.
-- 유일성은 두 개의 독립 UNIQUE로 막는다. MySQL UNIQUE는 NULL을 중복 허용하므로 서로의 행에 영향을 주지 않는다.
-- 조회 집계 대상(D10)·로그인 전환·보관 기간은 미확정이라 스키마에서 결정하지 않는다.
CREATE TABLE post_daily_view (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    post_id    BIGINT       NOT NULL,
    view_date  DATE         NOT NULL COMMENT 'KST 기준 조회 날짜',
    member_id  BIGINT       NULL COMMENT '로그인 조회자',
    guest_hash VARBINARY(32) NULL COMMENT '비회원 조회자의 정규화·해시 값(32바이트). 원본 쿠키·IP 저장 금지',
    created_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_post_daily_view_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_post_daily_view_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT uk_post_daily_view_member UNIQUE (post_id, view_date, member_id),
    CONSTRAINT uk_post_daily_view_guest UNIQUE (post_id, view_date, guest_hash),
    CONSTRAINT ck_post_daily_view_viewer CHECK ((member_id IS NULL) <> (guest_hash IS NULL)),
    CONSTRAINT ck_post_daily_view_guest_hash CHECK (guest_hash IS NULL OR LENGTH(guest_hash) = 32),
    INDEX idx_post_daily_view_view_date (view_date),
    INDEX idx_post_daily_view_member_id (member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
