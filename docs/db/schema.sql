-- AgriHungry DB Schema.sql (과제 제출용 합본)
--
-- 이 파일은 직접 고치지 않는다. 원본은 src/main/resources/db/migration 의 Flyway 마이그레이션이며,
-- 어긋나면 마이그레이션이 옳다.
--
-- 만든 방법: bash scripts/docs/build-schema-sql.sh
--   마이그레이션을 버전 순서로 내용 변경 없이 이어 붙이고, 각 파일 앞에 파일 이름 주석을 둔다.
--   이 머리말은 scripts/docs/schema-sql-header.sql 이다. 마이그레이션을 더하거나 바꾸면 다시 만든다.
-- 기준 커밋: 처음 만든 때의 dev d403801. 지금 담긴 범위는 아래의 파일 이름 주석을 본다.
--
-- 적용 방법: 빈 MySQL 8.4 데이터베이스에 적용한다.
--   mysql --default-character-set=utf8mb4 -u <계정> -p <데이터베이스> < schema.sql
--   데이터베이스 기본 문자셋은 utf8mb4, 콜레이션은 utf8mb4_0900_ai_ci 를 쓴다(compose.yaml 과 같다).
--   이 방법은 flyway_schema_history 를 만들지 않는다. 이렇게 만든 데이터베이스에 애플리케이션을 연결해 쓰지 말고,
--   애플리케이션 실행용 데이터베이스는 Flyway 에 맡긴다.
--
-- 초기 데이터: 가격 카탈로그(지역 price_region 14행, 품목 price_item 12행)의 INSERT 만 있다.
--   가격 관측값, 회원, 게시글 같은 운영 데이터는 없다.

-- ===== V202611301000__create_member.sql =====
-- 회원 (W06, 35 API 명세 v2 §1·§2, 16 회원·인증, 41-6 DB 네이밍)
-- 탈퇴는 soft delete(status = WITHDRAWN). 이메일·닉네임 유일성은 활성 회원에만 적용한다.
-- MySQL은 부분 인덱스가 없으므로 활성일 때만 값을 갖는 생성 컬럼에 UNIQUE를 건다(NULL은 중복 허용).
-- 따라서 탈퇴 직후 같은 이메일·닉네임으로 새 회원(새 id)을 만들 수 있다.
CREATE TABLE member (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    email             VARCHAR(255) NOT NULL COMMENT '로그인·연락 이메일. 서비스에서 소문자로 정규화해 저장',
    email_verified_at DATETIME(6)  NULL COMMENT '서비스가 소유권을 확인한 시각. 소셜 탈퇴 재확인 메일 발송 기준(M-18)',
    password_hash     VARCHAR(255) NULL COMMENT 'DelegatingPasswordEncoder 해시({bcrypt}...). 소셜 전용 계정은 NULL',
    nickname          VARCHAR(12)  NOT NULL COMMENT '한글 완성형·영문·숫자 2~12자',
    bio               VARCHAR(255) NULL COMMENT '자기소개. 허용 문자·최대 길이는 팀 확인 후 조정',
    profile_image_url VARCHAR(512) NULL,
    role              VARCHAR(20)  NOT NULL COMMENT 'USER, ADMIN',
    status            VARCHAR(20)  NOT NULL COMMENT 'ACTIVE, WITHDRAWN',
    auth_version      INT          NOT NULL DEFAULT 0 COMMENT '비밀번호 재설정 등 전체 세션 무효화 시 증가. Redis 세션의 값과 비교',
    withdrawn_at      DATETIME(6)  NULL,
    active_email      VARCHAR(255) GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN email END) STORED,
    active_nickname   VARCHAR(12)  GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN nickname END) STORED,
    created_at        DATETIME(6)  NOT NULL,
    updated_at        DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_member_active_email UNIQUE (active_email),
    CONSTRAINT uk_member_active_nickname UNIQUE (active_nickname),
    CONSTRAINT ck_member_role CHECK (role IN ('USER', 'ADMIN')),
    CONSTRAINT ck_member_status CHECK (
        (status = 'ACTIVE' AND withdrawn_at IS NULL)
        OR (status = 'WITHDRAWN' AND withdrawn_at IS NOT NULL))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202611301010__create_social_account.sql =====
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

-- ===== V202612010900__create_member_signup_consent.sql =====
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

-- ===== V202612010910__create_community.sql =====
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

-- ===== V202612010935__create_follow.sql =====
-- 팔로우 관계 (W23, SCRUM-37 스키마만, 35 API 명세 v2 M-10~M-13·M-6 탈퇴 처리, 16 삭제 정책, 41-6 DB 네이밍)
-- W06 member(V202611301000)에만 의존한다. API·서비스·JPA는 이 마이그레이션의 범위가 아니다.
--
-- 행 하나 = follower_id가 following_id를 팔로우하는 유효 관계.
--  * 팔로우 해제(M-13)와 탈퇴(M-6)는 행을 물리 삭제(hard delete)한다. 해제 이력·soft delete 컬럼을 두지 않는다.
--  * 회원은 soft delete(status = WITHDRAWN)라 member 행이 남는다. 탈퇴 트랜잭션이 양방향 관계 행을 지운다.
--  * FK에 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE가 없으므로 member 물리 삭제는
--    관계 행이 남아 있으면 실패하며, 자기 팔로우 CHECK도 참조 동작이 없는 FK 컬럼이라 MySQL에서 허용된다.
-- 개수(D32 followerCount·followingCount)는 비정규화 컬럼 없이 관계 행을 COUNT한다. 자세한 기준은 docs/db/follow.md.
-- 목록 정렬 방식(D14 팔로잉 탭 커서/번호)은 미확정이며, 두 방식이 공통으로 쓰는 (created_at, id) 순서만 인덱스로 지원한다.
-- 시간 컬럼은 KST DATETIME(6)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

CREATE TABLE follow (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    follower_id        BIGINT      NOT NULL COMMENT '팔로우하는 회원(viewer)',
    following_id       BIGINT      NOT NULL COMMENT '팔로우 대상 회원(M-12 경로의 memberId)',
    created_at         DATETIME(6) NOT NULL COMMENT '관계 생성 시각. 팔로워·팔로잉 목록 정렬 기준',
    updated_at         DATETIME(6) NOT NULL COMMENT '41-6 공통 컬럼. 관계 행은 수정하지 않으므로 created_at과 같다',
    PRIMARY KEY (id),
    CONSTRAINT fk_follow_follower_member FOREIGN KEY (follower_id) REFERENCES member (id),
    CONSTRAINT fk_follow_followee_member FOREIGN KEY (following_id) REFERENCES member (id),
    -- 중복 팔로우 차단(ALREADY_FOLLOWING). follower 기준 팔로잉 수·isFollowing 조회도 이 인덱스가 커버한다.
    CONSTRAINT uk_follow_follower_id_following_id UNIQUE (follower_id, following_id),
    -- 자기 팔로우 차단(CANNOT_FOLLOW_SELF). API는 이 제약 전에 400으로 거부하며 DB는 최종 방어선이다.
    CONSTRAINT ck_follow_not_self CHECK (follower_id <> following_id),
    -- M-11 팔로워 목록과 팔로워 수: followee 기준, 관계 생성 순서(created_at DESC, id DESC).
    INDEX idx_follow_following_id_created_at_id (following_id, created_at, id),
    -- M-10 팔로잉 목록: follower 기준, 관계 생성 순서. D14 결정(커서/번호)과 무관하게 같은 정렬을 쓴다.
    INDEX idx_follow_follower_id_created_at_id (follower_id, created_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612011500__create_notification.sql =====
-- 사용자 인앱 알림 (W35, SCRUM-49, 35 API 명세 v2 §6 N-1~N-4, 41-6 DB 네이밍)
-- member(V202611301000)·post/comment(V202612010910)에 의존한다. 상세 설계와 가안은 docs/db/notification.md.
--
-- 행 하나 = 수신자(recipient_id)가 받은 알림 한 건. 원천 이벤트를 (source_type, source_id)로 기록한다.
--  * FOLLOW         : source = FOLLOW  / follow.id   (follow는 hard delete라 FK 없음)
--  * FOLLOWING_POST : source = POST    / post.id     (post_id = source_id)
--  * COMMENT·MENTION: source = COMMENT / comment.id  (comment_id = source_id, post_id = 댓글의 게시글)
-- 같은 수신자·같은 원천 이벤트는 uk_notification_source_recipient로 한 건만 허용한다.
-- 댓글과 언급이 같은 수신자에게 겹치면 원천이 같은 댓글이므로 한 건(MENTION 우선, 서비스가 결정)만 저장된다.
--
-- 미확정(15 D15): 보관 기간·삭제된 대상(target) 처리·탈퇴 actor 표시는 이 스키마에서 결정하지 않는다.
--  * 대상 게시글·댓글은 soft delete라 행이 남으므로 FK는 기본 동작(거부)으로 둔다. CASCADE·SET NULL 없음.
--  * 보관 기간 정리 작업·인덱스는 D15 확정 후 별도 마이그레이션으로 추가한다.
-- 시간 컬럼은 KST DATETIME(6)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

CREATE TABLE notification (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    recipient_id BIGINT      NOT NULL COMMENT '알림을 받는 회원',
    actor_id     BIGINT      NOT NULL COMMENT '이벤트를 일으킨 회원. 탈퇴(soft) 후에도 유지',
    type         VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'FOLLOW, FOLLOWING_POST, COMMENT, MENTION',
    source_type  VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '중복 판정용 원천 종류: FOLLOW, POST, COMMENT',
    source_id    BIGINT      NOT NULL COMMENT '원천 행 ID(follow.id, post.id, comment.id)',
    post_id      BIGINT      NULL COMMENT 'target 게시글. FOLLOW는 NULL',
    comment_id   BIGINT      NULL COMMENT 'target 댓글. COMMENT·MENTION만',
    read_at      DATETIME(6) NULL COMMENT '처음 읽음 처리한 시각. NULL이면 미읽음',
    created_at   DATETIME(6) NOT NULL,
    updated_at   DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_notification_recipient_member FOREIGN KEY (recipient_id) REFERENCES member (id),
    CONSTRAINT fk_notification_actor_member FOREIGN KEY (actor_id) REFERENCES member (id),
    CONSTRAINT fk_notification_post FOREIGN KEY (post_id) REFERENCES post (id),
    CONSTRAINT fk_notification_comment FOREIGN KEY (comment_id) REFERENCES comment (id),
    -- 같은 수신자에게 같은 원천 이벤트의 알림은 한 건(동시 요청 포함 최종 방어선).
    -- 원천을 앞에 둔다: 수신자 목록 쿼리가 이 키를 고르지 않게 하고, 원천(게시글·댓글) 기준 조회(D15 삭제 대상 처리)에도 쓸 수 있다.
    CONSTRAINT uk_notification_source_recipient UNIQUE (source_type, source_id, recipient_id),
    -- 자기 행동은 알리지 않는다(API v2 §6 "다른 회원이").
    CONSTRAINT ck_notification_not_self CHECK (recipient_id <> actor_id),
    -- 종류별 필수 target은 IS NOT NULL을 먼저 명시한다. MySQL CHECK는 결과가 UNKNOWN이어도 통과하므로
    -- nullable 컬럼의 `post_id = source_id`만으로는 post_id가 NULL인 행을 막지 못한다(UNKNOWN OR FALSE = UNKNOWN).
    -- 댓글 알림의 post_id가 그 댓글의 게시글인지는 다른 테이블 비교라 CHECK로 표현할 수 없어 서비스가 보장한다.
    CONSTRAINT ck_notification_type_source CHECK (
        (type = 'FOLLOW' AND source_type = 'FOLLOW' AND post_id IS NULL AND comment_id IS NULL)
        OR (type = 'FOLLOWING_POST' AND source_type = 'POST'
            AND post_id IS NOT NULL AND post_id = source_id AND comment_id IS NULL)
        OR (type IN ('COMMENT', 'MENTION') AND source_type = 'COMMENT'
            AND comment_id IS NOT NULL AND comment_id = source_id AND post_id IS NOT NULL)),
    CONSTRAINT ck_notification_read_at CHECK (read_at IS NULL OR read_at >= created_at),
    -- N-1 목록: 수신자별 createdAt DESC, id DESC 키셋.
    INDEX idx_notification_recipient_id_created_at_id (recipient_id, created_at, id),
    -- N-2 미읽음 수·N-4 전체 읽음: 수신자별 read_at IS NULL.
    INDEX idx_notification_recipient_id_read_at (recipient_id, read_at),
    INDEX idx_notification_actor_id (actor_id),
    INDEX idx_notification_post_id (post_id),
    INDEX idx_notification_comment_id (comment_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612011700__create_price.sql =====
-- 가격 데이터 계약 스키마 (SCRUM-65, 상위 SCRUM-40, 41-6 DB 네이밍)
-- 근거: Notion 15 가격 결정 DB(22행 모두 "결정완료(변경 가능)", 팀 최종 합의 아님)·API v2 §5 I-3/I-4,
--       대조 사본 agrihungry-ml docs/price-data-contract.md. 상세 계약·미결 항목은 docs/db/price.md.
--
-- 소유: BE Flyway가 스키마를 소유한다(15 확정 기준). ML 배치가 쓰고 BE가 읽는다. 이 파일은 계정·GRANT를 만들지 않는다.
-- 테이블·컬럼·인덱스 이름은 BE 제안이며 ML 공동 검토 전이다(Notion에서 이름을 정한 적 없음).
--
-- 범위:
--  * price_region / price_item       : 설정 가능한 지역·품목 카탈로그(행으로 추가·비활성, 코드 변경 없음). 이 파일은 데이터를 넣지 않는다.
--  * price_source_market             : 원천 시장 식별(D17). 공식 코드 확인 = 지역 + 코드, 미확인 = UNKNOWN + 지역 + 원천 시장명.
--  * price_daily_actual(+_market)    : 지역 대표 실측(D18·D19). 유효 시장 중앙값·시장 수·산출 규칙 버전, MISSING/COLLECTION_FAILED, 행 없음.
--  * price_prediction_batch / _result: 예측 배치 이력과 결과(D18·D21, I-4). 재생성은 새 배치, 이전 이력 보존.
-- 범위 밖: 시장 단위 원천 관측(L1)·수집 실행 기록·시장 이름 변경 검토 기록·표시(HALF_UP) 규칙·API·스케줄러·계정.
--
-- 공통 규칙:
--  * 코드·상태·버전·원천 이름은 utf8mb4_0900_as_cs: 대소문자·악센트·끝 공백(NO PAD)이 다르면 다른 값이다. 추정 병합을 막는다.
--  * 날짜(DATE)는 KST 달력 날짜, 시각(DATETIME(6))은 KST 벽시계 시각이며 값은 쓰는 쪽이 채운다(DEFAULT 없음, W06과 동일).
--  * 금액은 원(KRW) 단위 DECIMAL(14,4)이며 저장 금액은 모두 양수(CHECK). 실측 중앙값은 반올림하지 않은 정확한 값,
--    예측값·구간은 쓰는 쪽이 HALF_UP 소수 넷째 자리로 반올림해 넣는다. MySQL은 넘치는 소수 자릿수를 오류 없이 반올림하므로
--    그 동작에 기대지 않는다. 정수 표시 반올림은 API 계층 몫(D18).
--  * 2026-12-01 사용자 승인으로 Notion 권장안을 작업 결정으로 채택(팀 교차 확인 전). 세부는 docs/db/price.md §0.
--  * MySQL CHECK는 결과가 UNKNOWN이면 통과하므로 nullable 컬럼 조건은 IS NULL / IS NOT NULL을 명시한다.

-- ---------------------------------------------------------------------------------------------
-- 카탈로그
-- ---------------------------------------------------------------------------------------------

CREATE TABLE price_region (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    source_region_code VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천(KAMIS) 지역코드, 예: 3311',
    name               VARCHAR(50) NOT NULL COMMENT '표시용 지역명, 예: 청주',
    active             BOOLEAN     NOT NULL COMMENT '서비스 지원 여부. 지원 범위는 W30 미정',
    created_at         DATETIME(6) NOT NULL,
    updated_at         DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_region_source_region_code UNIQUE (source_region_code),
    CONSTRAINT ck_price_region_code_not_blank CHECK (source_region_code <> '')
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = API itemId 하나 = 품목·품종·등급·단위 조합(D17). 단위가 바뀌면 다른 item이다(단위 변경 탐지는 ML).
CREATE TABLE price_item (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    category_code VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 부류코드, 예: 200',
    product_code  VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 품목코드, 예: 211',
    variety_code  VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 품종코드, 예: 03',
    grade_code    VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '원천 등급코드, 예: 04',
    unit          VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천 정보조사 단위 문자열(kindname 괄호·공식 산물 단위), 예: 1포기, 10개, 1kg',
    product_name  VARCHAR(50) NOT NULL COMMENT '예: 배추',
    variety_name  VARCHAR(50) NOT NULL COMMENT '예: 가을',
    grade_name    VARCHAR(50) NOT NULL COMMENT '예: 상품',
    active        BOOLEAN     NOT NULL COMMENT '서비스 지원 여부. 지원 범위는 W30 미정',
    created_at    DATETIME(6) NOT NULL,
    updated_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_item_codes_unit UNIQUE (category_code, product_code, variety_code, grade_code, unit),
    CONSTRAINT ck_price_item_codes_not_blank CHECK (
        category_code <> '' AND product_code <> '' AND variety_code <> '' AND grade_code <> '' AND unit <> '')
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 원천 시장 (D17)
-- ---------------------------------------------------------------------------------------------

-- 식별: CONFIRMED = (region_id, market_code), UNKNOWN = (region_id, source_market_name).
-- 두 행을 하나로 합치는 컬럼(병합 대상·별칭)은 두지 않는다. UNKNOWN 시장이 나중에 공식 코드로 확인되거나 이름이 바뀌어도
-- 기존 행을 고치거나 합치지 않고, 새 행 + 검토 기록으로 처리한다(검토 기록 절차는 미정, 이 스키마에 없음).
-- 같은 지역에 같은 원천 이름의 UNKNOWN 행과 CONFIRMED 행이 함께 있을 수 있다(자동 병합 금지).
CREATE TABLE price_source_market (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    region_id           BIGINT       NOT NULL COMMENT '원천 응답의 지역 소속. 다른 지역으로 옮기지 않는다',
    market_code         VARCHAR(10)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NULL
        COMMENT '공식 코드표에서 지역코드 + 시장명으로 확인한 시장코드. UNKNOWN이면 NULL',
    market_code_status  VARCHAR(10)  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'CONFIRMED, UNKNOWN',
    source_market_name  VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '원천 응답 marketname 원문(공백·대소문자 정규화 없음)',
    unknown_market_name VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs
        GENERATED ALWAYS AS (IF(market_code_status = 'UNKNOWN', source_market_name, NULL)) STORED
        COMMENT 'UNKNOWN 식별 키(파생). CONFIRMED는 NULL',
    first_observed_date DATE         NULL COMMENT '원천에서 처음 관측한 날짜(KST)',
    last_observed_date  DATE         NULL COMMENT '원천에서 마지막으로 관측한 날짜(KST)',
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_source_market_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    -- NULL은 유일 키에서 서로 다르므로 UNKNOWN(market_code NULL) 행은 아래 키로만 구분된다.
    CONSTRAINT uk_price_source_market_region_id_market_code UNIQUE (region_id, market_code),
    CONSTRAINT uk_price_source_market_region_id_unknown_market_name UNIQUE (region_id, unknown_market_name),
    -- 사용 시장 이력(price_daily_actual_market)이 같은 지역의 시장만 가리키도록 복합 FK 대상으로 쓴다.
    CONSTRAINT uk_price_source_market_region_id_id UNIQUE (region_id, id),
    CONSTRAINT ck_price_source_market_code_status CHECK (
        (market_code_status = 'CONFIRMED' AND market_code IS NOT NULL AND market_code <> '')
        OR (market_code_status = 'UNKNOWN' AND market_code IS NULL)),
    CONSTRAINT ck_price_source_market_name_not_blank CHECK (source_market_name <> ''),
    CONSTRAINT ck_price_source_market_observed CHECK (
        first_observed_date IS NULL OR last_observed_date IS NULL OR first_observed_date <= last_observed_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 지역 대표 실측 (D18·D19)
-- ---------------------------------------------------------------------------------------------

-- 행 하나 = 지역·item·날짜의 대표값 한 건. 원천 행이 없는 날짜(주말·비수기 등)는 행을 만들지 않는다(= 없음, I-3 미반환).
--  * TRADED            : 유효 시장 가격의 정확한 중앙값. valid_market_count >= 1
--  * MISSING           : 그날 원천 행이 있는 시장이 모두 '-'(유효 0곳). price NULL. 0원·휴장·미거래로 바꾸지 않는다
--  * COLLECTION_FAILED : 수집 실패 근거(collection_ref)가 있을 때만. price NULL, 시장 수 0
-- CLOSED·NO_TRADE 같은 상태는 근거 없이 만들지 않으므로 허용하지 않는다.
CREATE TABLE price_daily_actual (
    id                   BIGINT            NOT NULL AUTO_INCREMENT,
    region_id            BIGINT            NOT NULL,
    item_id              BIGINT            NOT NULL,
    price_date           DATE              NOT NULL COMMENT '원천 조사일(KST)',
    status               VARCHAR(20)       CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'TRADED, MISSING, COLLECTION_FAILED',
    price                DECIMAL(14, 4)    NULL COMMENT '원/단위(item.unit). 반올림하지 않은 정확한 중앙값. TRADED만',
    valid_market_count   SMALLINT UNSIGNED NOT NULL COMMENT '중앙값에 쓴 유효 가격 시장 수',
    missing_market_count SMALLINT UNSIGNED NOT NULL COMMENT '그날 원천 가격이 ''-''인 시장 수',
    calc_rule_version    VARCHAR(40)       CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '대표값 산출 규칙 버전(ML 발급). 표시 규칙 버전과 별개',
    collection_ref       VARCHAR(128)      CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NULL
        COMMENT '근거 수집 실행·시도 식별자(ML 발급). COLLECTION_FAILED는 필수',
    created_at           DATETIME(6)       NOT NULL,
    updated_at           DATETIME(6)       NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_daily_actual_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT fk_price_daily_actual_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    -- I-3 기간 조회·D33 직전 유효 거래가 조회의 키이기도 하다.
    CONSTRAINT uk_price_daily_actual_region_id_item_id_price_date UNIQUE (region_id, item_id, price_date),
    CONSTRAINT uk_price_daily_actual_id_region_id UNIQUE (id, region_id),
    CONSTRAINT ck_price_daily_actual_status CHECK (
        (status = 'TRADED' AND price IS NOT NULL AND price > 0 AND valid_market_count >= 1)
        OR (status = 'MISSING' AND price IS NULL AND valid_market_count = 0 AND missing_market_count >= 1)
        OR (status = 'COLLECTION_FAILED' AND price IS NULL AND valid_market_count = 0
            AND missing_market_count = 0 AND collection_ref IS NOT NULL AND collection_ref <> '')),
    CONSTRAINT ck_price_daily_actual_calc_rule_version_not_blank CHECK (calc_rule_version <> ''),
    INDEX idx_price_daily_actual_item_id (item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 대표값에 쓴 유효 시장 목록(D18 "사용 시장 이력 내부 기록"). 공개 API에는 노출하지 않는다.
-- 복합 FK로 같은 지역의 실측·시장만 연결된다. 행 수 = valid_market_count 일치는 CHECK로 표현할 수 없어 ML이 같은 트랜잭션에서 보장한다.
CREATE TABLE price_daily_actual_market (
    daily_actual_id  BIGINT      NOT NULL,
    source_market_id BIGINT      NOT NULL,
    region_id        BIGINT      NOT NULL COMMENT '복합 FK용. 실측·시장의 지역과 같다',
    created_at       DATETIME(6) NOT NULL,
    PRIMARY KEY (daily_actual_id, source_market_id),
    CONSTRAINT fk_price_daily_actual_market_actual FOREIGN KEY (daily_actual_id, region_id)
        REFERENCES price_daily_actual (id, region_id),
    CONSTRAINT fk_price_daily_actual_market_market FOREIGN KEY (region_id, source_market_id)
        REFERENCES price_source_market (region_id, id),
    INDEX idx_price_daily_actual_market_actual_region (daily_actual_id, region_id),
    INDEX idx_price_daily_actual_market_region_market (region_id, source_market_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ---------------------------------------------------------------------------------------------
-- 예측 (D18·D21, API v2 I-4)
-- ---------------------------------------------------------------------------------------------

-- 행 하나 = 예측 실행 한 번. 같은 기준일의 재생성·과거 기준일 재실행도 새 행이며 이전 배치는 지우거나 덮어쓰지 않는다.
--  * RUNNING   : 결과 적재 중. API에 노출하지 않는다
--  * SUCCEEDED : 정상 배치. generated_at 필수. API 선택 대상
--  * FAILED    : 실패(내부 상태). 공개 실패 사유 코드 없음
CREATE TABLE price_prediction_batch (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    batch_key     VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'ML이 발급하는 고유 배치 식별자(재시도 시 같은 배치를 다시 만들지 않기 위함)',
    base_date     DATE        NOT NULL COMMENT '예측 기준일(KST) = API baseDate',
    model_version VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'API modelVersion',
    status        VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'RUNNING, SUCCEEDED, FAILED',
    generated_at  DATETIME(6) NULL COMMENT '결과 생성 완료 시각(KST) = API generatedAt. SUCCEEDED는 필수',
    created_at    DATETIME(6) NOT NULL,
    updated_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_price_prediction_batch_batch_key UNIQUE (batch_key),
    CONSTRAINT ck_price_prediction_batch_status CHECK (
        (status = 'SUCCEEDED' AND generated_at IS NOT NULL) OR status IN ('RUNNING', 'FAILED')),
    CONSTRAINT ck_price_prediction_batch_not_blank CHECK (batch_key <> '' AND model_version <> ''),
    -- 최신 정상 배치 선택: status = SUCCEEDED, base_date DESC, generated_at DESC, id DESC (docs/db/price.md §6.3).
    INDEX idx_price_prediction_batch_status_base_date_generated_at (status, base_date, generated_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = 배치·item·지역·대상일·간격의 예측값 한 건. 적재 후 수정하지 않는다(이력 보존).
CREATE TABLE price_prediction_result (
    id                  BIGINT         NOT NULL AUTO_INCREMENT,
    batch_id            BIGINT         NOT NULL,
    item_id             BIGINT         NOT NULL,
    region_id           BIGINT         NOT NULL,
    target_date         DATE           NOT NULL COMMENT '예측 대상일(KST) = API predictions[].date',
    prediction_interval VARCHAR(20)    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT 'API interval. 허용 값은 검증된 간격만이며 미정(주별은 검증 전 미제공)',
    predicted_price     DECIMAL(14, 4) NOT NULL
        COMMENT '원/단위(item.unit). 쓰는 쪽이 HALF_UP 소수 넷째 자리로 반올림한 값(DB 암묵 반올림에 기대지 않음)',
    lower_bound         DECIMAL(14, 4) NULL COMMENT '검증 전 NULL. 값이 있으면 predicted_price와 같은 변환 규칙',
    upper_bound         DECIMAL(14, 4) NULL COMMENT '검증 전 NULL. 값이 있으면 predicted_price와 같은 변환 규칙',
    created_at          DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_price_prediction_result_batch FOREIGN KEY (batch_id) REFERENCES price_prediction_batch (id),
    CONSTRAINT fk_price_prediction_result_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    CONSTRAINT fk_price_prediction_result_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT uk_price_prediction_result_batch_item_region_target_interval
        UNIQUE (batch_id, item_id, region_id, target_date, prediction_interval),
    CONSTRAINT ck_price_prediction_result_interval_not_blank CHECK (prediction_interval <> ''),
    -- 저장 금액은 양수(반올림 후 0 이하가 되는 값은 쓰는 쪽이 거부하며, 이 CHECK가 최종 방어선).
    CONSTRAINT ck_price_prediction_result_amounts_positive CHECK (
        predicted_price > 0
        AND (lower_bound IS NULL OR lower_bound > 0)
        AND (upper_bound IS NULL OR upper_bound > 0)),
    CONSTRAINT ck_price_prediction_result_bounds CHECK (
        (lower_bound IS NULL OR lower_bound <= predicted_price)
        AND (upper_bound IS NULL OR upper_bound >= predicted_price)),
    -- 최신 정상 배치 선택 시 "조건(item·지역·간격)에 맞는 결과가 있는 배치" 확인용.
    INDEX idx_price_prediction_result_item_region_interval_batch (item_id, region_id, prediction_interval, batch_id),
    INDEX idx_price_prediction_result_region_id (region_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612011800__add_member_profile_image_key.sql =====
-- 프로필 이미지 객체 키 (W18, SCRUM-32, 35 API 명세 v2 M-3·M-4)
-- M-3(교체)·M-4(해제)가 이전 저장소(R2) 객체를 지우려면 URL이 아닌 객체 키가 필요하다.
-- profile_image_url은 기존 읽기 경로(M-1·M-7·작성자 요약·댓글·알림·검색)가 그대로 쓰는 공개 URL이며 업로드 시 같은 트랜잭션에서 함께 채운다.
-- profile_image_key가 NULL인데 profile_image_url만 있는 행(이 마이그레이션 이전 값, 외부 URL)은 서비스가 만든 객체가 아니므로 삭제 대상이 아니다.
-- 임시 업로드 메타데이터·정리 주기·R2/DB 복구(D11)는 여기서 정하지 않는다.
ALTER TABLE member
    ADD COLUMN profile_image_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL
        COMMENT '서비스가 업로드한 프로필 이미지 객체 키(대소문자 구분). NULL이면 소유 객체 없음'
        AFTER profile_image_url;

-- ===== V202612021000__post_image_lifecycle.sql =====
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

-- ===== V202612031000__add_signup_consent_document_version.sql =====
-- 가입 동의 문서 묶음 버전 기록 (SCRUM-21, Notion D02).
-- 가입 화면이 실제로 보여 준 문서 버전 중 서버가 승인 버전으로 확인한 값만 저장한다.
-- NULL = 버전 확인 불가. 기존 행과 버전을 보내지 않은 가입은 NULL로 남긴다.
-- DEFAULT를 두지 않고 기존 행을 UPDATE하지 않는다(어떤 버전도 소급하지 않는다).
-- NULL 허용 컬럼이므로 이 컬럼을 모르는 이전 앱의 INSERT도 그대로 동작한다.
ALTER TABLE member_signup_consent
    ADD COLUMN document_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '확인된 가입 문서 묶음 버전. NULL은 확인 불가' AFTER marketing_accepted;

-- ===== V202612041000__create_profile_image_cleanup.sql =====
-- 프로필 이미지 이전 객체 삭제 대기열 (SCRUM-36, 35 API 명세 v2 M-3·M-4, 15 D11 작업 결정)
-- 명세: "교체·삭제에서 DB 연결 해제와 파일 정리 작업 기록을 함께 커밋하고 R2 삭제를 재시도합니다."
-- M-3(교체)·M-4(해제)가 member.profile_image_key를 바꾸는 트랜잭션에서 이전 키를 넣는다. 행이 있다는 것은 연결 해제가 커밋됐다는 뜻이다.
-- 객체 삭제가 확인되면 행을 지우고, 실패하면 남겨 작업자가 다시 시도한다.
-- post_image_cleanup과 분리한다: 저장소(app.image)·참조 판정(member.profile_image_key)이 다르다.
-- member FK는 두지 않는다. 정리 기록은 회원 상태와 무관하게 객체가 지워질 때까지 남는다. member_id는 소유 접두어와 참조 확인에 쓴다.
CREATE TABLE profile_image_cleanup (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    member_id       BIGINT       NOT NULL COMMENT '객체를 소유했던 회원',
    object_key      VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '프로필 이미지 저장소의 객체 키',
    attempts        INT          NOT NULL COMMENT '삭제를 시도하려고 가져간 횟수. 0이면 아직 시도 전',
    next_attempt_at DATETIME(6)  NOT NULL COMMENT '다음 처리 가능 시각(KST). 가져갈 때 임대 시각으로 미룬다',
    last_error      VARCHAR(255) NULL COMMENT '마지막 실패 종류(예외 클래스명). 자격 증명·응답 본문은 넣지 않는다',
    created_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_profile_image_cleanup_object_key UNIQUE (object_key),
    CONSTRAINT ck_profile_image_cleanup_attempts CHECK (attempts >= 0),
    INDEX idx_profile_image_cleanup_next_attempt_at (next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612041500__add_notification_created_at_index.sql =====
-- 알림 보관 기간 정리 후보 조회용 인덱스 (SCRUM-49, 2026-12-04 요청자 결정 · 15 D15).
-- 정리 작업은 생성 시각이 기준보다 이른 알림을 오래된 순으로 작은 묶음씩 지운다: SELECT id ... WHERE created_at < ? ORDER BY created_at, id LIMIT ?.
-- 기존 인덱스는 모두 recipient_id·post_id 등이 앞이라 이 조건에 쓸 수 없어 전체 스캔이 된다. (created_at, id)는 커버링이고 정렬도 인덱스 순서다.
--
-- 이 마이그레이션은 인덱스만 추가하며 데이터를 지우거나 바꾸지 않는다. 90일은 개발 기준이고, 정리 작업은 app.notification.retention.enabled=true를
-- local·test 프로필에서만 켤 수 있다(운영 기본 꺼짐, prod에서 켜면 기동 거부). 운영 보관 기간·적용은 D25와 함께 별도로 확인한다(docs/db/notification.md §9).
CREATE INDEX idx_notification_created_at_id ON notification (created_at, id);

-- ===== V202612041600__create_auth_session_cleanup.sql =====
-- 탈퇴 회원의 Redis 인증 세션 정리 대기열 (SCRUM-27, 35 API 명세 v2 §2 탈퇴 처리, docs/db/member-auth.md)
-- 명세: "정리·Redis 폐기 재시도 기록을 한 DB 트랜잭션으로 처리합니다."
-- 탈퇴 트랜잭션이 회원을 WITHDRAWN으로 바꾸며 함께 넣는다. 행이 있다는 것은 탈퇴가 커밋됐고 Redis 정리가 아직 확인되지 않았다는 뜻이다.
-- 인증 차단은 회원 상태가 하며 이 행과 무관하다. 회원의 세션 목록이 비면 행을 지우고, 실패하면 남겨 작업자가 다시 시도한다.
-- Redis 키·세션 id·토큰 해시는 저장하지 않는다. 지울 키는 처리 시점의 회원 세션 목록에서 읽는다.
-- member FK는 두지 않는다. 정리 기록은 회원 행의 보관·파기와 무관하게 정리가 끝날 때까지 남는다. 회원 id는 재사용하지 않는다.
CREATE TABLE auth_session_cleanup (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    member_id       BIGINT       NOT NULL COMMENT '탈퇴한 회원',
    attempts        INT          NOT NULL COMMENT '마지막 진전 이후 정리를 시도하려고 가져간 횟수. 0이면 대기 중',
    next_attempt_at DATETIME(6)  NOT NULL COMMENT '다음 처리 가능 시각(KST). 가져갈 때 임대 시각으로 미룬다',
    last_error      VARCHAR(255) NULL COMMENT '마지막 실패 종류(예외 클래스명). Redis 키·토큰 정보는 넣지 않는다',
    created_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_auth_session_cleanup_member_id UNIQUE (member_id),
    CONSTRAINT ck_auth_session_cleanup_attempts CHECK (attempts >= 0),
    INDEX idx_auth_session_cleanup_next_attempt_at (next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612051000__seed_service_price_catalog.sql =====
-- 1단계 서비스 가격 카탈로그 초기 데이터 (SCRUM-41). 지역 5행 + 품목 2행. 상세·ID 규칙: docs/db/price.md §3.3.
-- 원천 값 근거: agrihungry-ml docs/scrum69-actual-catalog-handoff.md 2장(ML 권고, BE 승인 대기). 제공 조합은 이 파일이 아니라
-- src/main/resources/price/service-actual-list.json이 정한다. 가격 API는 이 행이 들어가도 기본 꺼짐이다.
--
-- ID는 환경마다 같아야 하므로 명시한다(자동 증가에 맡기지 않는다). 품목 101·102, 지역 101~105. 103·104는 2단계 품목(배추·무) 예약이며 넣지 않는다.
-- 충돌 처리: INSERT IGNORE·ON DUPLICATE KEY UPDATE를 쓰지 않는다. 같은 ID, 같은 지역코드, 같은 품목 코드·단위의 행이 이미 있으면
-- 마이그레이션이 실패하고 기존 행은 바뀌지 않는다. 다른 ID의 행을 조용히 덮거나 건너뛰면 환경마다 itemId가 달라지기 때문이다.
-- 시각은 KST 벽시계이며 쓰는 쪽이 채운다. 세션 시간대와 무관하게 UTC + 9시간으로 계산한다.

INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)
VALUES
    (101, '3211', '춘천', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (102, '3214', '강릉', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (103, '3311', '청주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (104, '3511', '전주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (105, '3711', '포항', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name, variety_name,
                        grade_name, active, created_at, updated_at)
VALUES
    (101, '200', '245', '00', '04', '1kg', '양파', '양파', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (102, '400', '411', '05', '04', '10개', '사과', '후지', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

-- 예약 ID(품목 103·104, 지역 106~) 보호: ID 없이 넣는 행은 1000부터 받는다. MySQL의 ALTER는 암묵 커밋을 일으키므로
-- 반드시 위 두 INSERT 뒤, 파일 맨 끝에 둔다(INSERT가 충돌하면 여기까지 오지 않아 초기 행이 남지 않는다).
ALTER TABLE price_region AUTO_INCREMENT = 1000;
ALTER TABLE price_item AUTO_INCREMENT = 1000;

-- ===== V202612071000__add_service_price_regions.sql =====
-- 서비스 가격 지역 9곳 추가 (SCRUM-41). 기존 5곳(101~105, V202612051000)은 건드리지 않는다. 상세·ID 규칙: docs/db/price.md §3.3.
-- 근거: KAMIS 공식 API 문서 "소매가격 선택가능 지역" + 2026-12-07 KAMIS 조회(양파 200/245/00/04 1kg · 사과 400/411/05/04 10개,
-- 2026-11-07 ~ 2026-12-06, 요청 22건)에서 9곳 모두 두 품목의 시장 가격 행이 평일 19일씩 확인됨(의정부 3113·김해 3818은 값 없음 → 제외).
-- 제공 조합은 이 파일이 아니라 src/main/resources/price/service-actual-list.json(service-actual-v2)이 정한다.
--
-- ID는 환경마다 같아야 하므로 명시한다(106부터 아래 순서대로 114까지). 충돌 처리는 기존 규칙과 같다: INSERT IGNORE·
-- ON DUPLICATE KEY UPDATE를 쓰지 않으며, 같은 ID나 같은 지역코드의 행이 이미 있으면 마이그레이션이 실패하고 아무 행도 남지 않는다
-- (ALTER TABLE 같은 암묵 커밋 문장이 없어 한 INSERT가 통째로 되돌려진다).
-- AUTO_INCREMENT는 다시 올리지 않는다: V202612051000이 이미 1000으로 올렸고, 명시 ID(106~114)의 INSERT는 그 값을 바꾸지 않는다.
-- 시각은 KST 벽시계(UTC + 9시간).

INSERT INTO price_region (id, source_region_code, name, active, created_at, updated_at)
VALUES
    (106, '3111', '수원', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (107, '3112', '성남', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (108, '3138', '고양', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (109, '3145', '용인', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (110, '3411', '천안', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (111, '3613', '순천', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (112, '3714', '안동', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (113, '3814', '창원', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (114, '3911', '제주', TRUE, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

-- ===== V202612081000__create_provider_revocation_outbox.sql =====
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

-- ===== V202612081500__create_ai_usage_log.sql =====
-- 생성형 AI 사용량 기록 (SCRUM-106, 18 AI 농사 도우미 기획 5.1, docs/ai/README.md)
-- 행 하나 = 회원의 질문 하나(도구 반복으로 모델을 여러 번 불러도 한 행). 토큰 수는 그 합이다.
-- 하루 한도 초과로 거절한 요청은 행을 남기지 않는다.
-- 질문·답 원문(question, answer)은 30일 뒤 NULL로 지우고 행과 나머지 값은 남긴다. 사진을 담는 열은 없다.
-- 회원은 soft delete라 member FK를 둔다(다른 회원 데이터 테이블과 같다). 탈퇴가 이 테이블을 바꾸지는 않는다.
-- 시간 컬럼은 KST DATETIME(6)이며 값은 애플리케이션이 채운다.
CREATE TABLE ai_usage_log (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    member_id          BIGINT       NOT NULL COMMENT '질문한 회원',
    profile            VARCHAR(40)  NOT NULL COMMENT '용도 이름(app.ai.profiles)',
    model              VARCHAR(100) NOT NULL COMMENT '제공처가 알려 준 모델. 응답을 받지 못했으면 설정한 모델',
    prompt_version     VARCHAR(60)  NULL COMMENT '<프롬프트 이름>.v<버전>. 프롬프트가 없으면 NULL',
    input_tokens       INT          NOT NULL COMMENT '입력 토큰 합',
    output_tokens      INT          NOT NULL COMMENT '출력 토큰 합',
    tools              VARCHAR(500) NULL COMMENT '실행한 도구 이름(쉼표 구분)',
    status             VARCHAR(20)  NOT NULL COMMENT 'SUCCESS, TIMEOUT, UNAVAILABLE, TOOL_LIMIT, ERROR',
    duration_ms        BIGINT       NOT NULL COMMENT '처리 시간',
    question           TEXT         NULL COMMENT '질문 원문. 30일 뒤 삭제',
    answer             TEXT         NULL COMMENT '답 원문. 30일 뒤 삭제',
    created_at         DATETIME(6)  NOT NULL,
    content_created_at DATETIME(6)  GENERATED ALWAYS AS (
        CASE WHEN question IS NULL AND answer IS NULL THEN NULL ELSE created_at END
    ) STORED COMMENT '원문이 남은 행만 created_at. 원문 정리 후보 조회용',
    PRIMARY KEY (id),
    CONSTRAINT fk_ai_usage_log_member FOREIGN KEY (member_id) REFERENCES member (id),
    CONSTRAINT ck_ai_usage_log_status
        CHECK (status IN ('SUCCESS', 'TIMEOUT', 'UNAVAILABLE', 'TOOL_LIMIT', 'ERROR')),
    CONSTRAINT ck_ai_usage_log_amounts CHECK (input_tokens >= 0 AND output_tokens >= 0 AND duration_ms >= 0),
    INDEX idx_ai_usage_log_member_id_created_at (member_id, created_at),
    INDEX idx_ai_usage_log_content_created_at (content_created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612081800__add_ai_usage_log_invalid_response_status.sql =====
-- 생성형 AI 사용량 기록의 상태에 INVALID_RESPONSE를 더한다 (SCRUM-107, docs/ai/README.md §7)
-- INVALID_RESPONSE = 답은 받았지만 기능이 요구한 형식이 아니어서 버린 질문.
-- CHECK만 바꾼다. 기존 다섯 값은 그대로 허용하므로 기존 행이 통과하고, 이전 애플리케이션으로 되돌려도 그 쓰기가 막히지 않는다.
-- status 열의 설명(COMMENT)은 처음 다섯 값 그대로다. 허용 값은 이 CHECK가 정한다.
ALTER TABLE ai_usage_log
    DROP CHECK ck_ai_usage_log_status,
    ADD CONSTRAINT ck_ai_usage_log_status
        CHECK (status IN ('SUCCESS', 'TIMEOUT', 'UNAVAILABLE', 'TOOL_LIMIT', 'INVALID_RESPONSE', 'ERROR'));

-- ===== V202612091000__create_challenge.sql =====
-- 챌린지 (SCRUM-112, 과제 명세 F1312 챌린지 등록·조회·삭제, F1313 참여·달성도, 35 API 명세 6-2 CH-1~CH-11, 41-6 DB 네이밍)
-- W06 member(V202611301000), 가격 지역·품목(V202612011700)에 의존한다. 1단계는 "영농 인증 챌린지"(type = CHECKIN)만 쓴다.
--
-- 삭제·보관 정책:
--  * 모든 FK는 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE·SET NULL로 데이터가 조용히 사라지지 않는다.
--  * 챌린지 삭제(CH-4)는 deleted_at을 채우는 soft delete이며 참여·인증 행은 그대로 남는다(내 챌린지 목록 CH-7에 deleted로 남는다).
--  * 회원 탈퇴(M-6)는 그 회원의 참여·인증 행을 같은 트랜잭션에서 hard delete한다(MemberWithdrawalService). member 행은 soft delete라 남는다.
--  * 그만두기(CH-6)는 participation 행을 지우지 않고 quit_at을 채운다. 다시 참여하면 같은 행의 quit_at을 비워 이전 인증 기록을 잇는다.
-- 챌린지 상태(UPCOMING·ONGOING·ENDED)와 참여 상태(JOINED·COMPLETED·FAILED·QUIT)는 저장하지 않고 KST 오늘 날짜와 인증 수로 계산한다.
-- 참여자 수·인증 수는 비정규화 컬럼 없이 행을 COUNT한다.
-- 시간 컬럼은 KST DATETIME(6), 날짜 컬럼은 KST 달력 날짜(DATE)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

CREATE TABLE challenge (
    id          BIGINT        NOT NULL AUTO_INCREMENT,
    type        VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'CHECKIN(영농 인증, 1단계), PRICE_GUESS(시세 맞히기, 2단계 예약). 대소문자 구분',
    title       VARCHAR(50)   NOT NULL COMMENT '유니코드 코드포인트 최대 50자',
    description VARCHAR(1000) NOT NULL COMMENT '유니코드 코드포인트 최대 1000자. 줄바꿈은 API가 LF로 정규화한 뒤 저장',
    image_key   VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL COMMENT '대표 이미지의 공개 저장소(app.image) 객체 키. NULL이면 이미지 없음',
    start_date  DATE          NOT NULL COMMENT '시작일(KST, 포함)',
    end_date    DATE          NOT NULL COMMENT '종료일(KST, 포함)',
    goal_count  INT           NOT NULL COMMENT '목표 인증 횟수. 달성도 = 인증 수 / 목표',
    item_id     BIGINT        NULL COMMENT '2단계(PRICE_GUESS) 예약. 지금은 항상 NULL',
    region_id   BIGINT        NULL COMMENT '2단계(PRICE_GUESS) 예약. 지금은 항상 NULL',
    created_by  BIGINT        NOT NULL COMMENT '등록한 관리자',
    created_at  DATETIME(6)   NOT NULL,
    updated_at  DATETIME(6)   NOT NULL,
    deleted_at  DATETIME(6)   NULL COMMENT 'soft delete 시각. NULL이면 노출 대상',
    PRIMARY KEY (id),
    CONSTRAINT fk_challenge_price_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    CONSTRAINT fk_challenge_price_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT fk_challenge_created_by_member FOREIGN KEY (created_by) REFERENCES member (id),
    CONSTRAINT ck_challenge_type CHECK (type IN ('CHECKIN', 'PRICE_GUESS')),
    CONSTRAINT ck_challenge_period CHECK (start_date <= end_date),
    CONSTRAINT ck_challenge_goal_count CHECK (goal_count >= 1),
    CONSTRAINT ck_challenge_deleted_at CHECK (deleted_at IS NULL OR deleted_at >= created_at),
    -- CH-2 목록: 시작일 내림차순, 같으면 ID 내림차순.
    INDEX idx_challenge_start_date_id (start_date, id),
    -- 이미지 정리 작업이 "이 키를 지금 가리키는가"를 확인할 때(challenge_image_cleanup 처리) 전체 테이블을 훑지 않게 한다.
    INDEX idx_challenge_image_key (image_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = 한 회원의 한 챌린지 참여. quit_at이 NULL이면 참여 중, 채워져 있으면 그만둔 상태다.
CREATE TABLE challenge_participation (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    challenge_id BIGINT      NOT NULL,
    member_id    BIGINT      NOT NULL,
    joined_at    DATETIME(6) NOT NULL COMMENT '처음 참여한 시각. 그만둔 뒤 다시 참여해도 바꾸지 않는다',
    quit_at      DATETIME(6) NULL COMMENT '그만둔 시각. NULL이면 참여 중. 재참여하면 다시 NULL',
    created_at   DATETIME(6) NOT NULL,
    updated_at   DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_challenge_participation_challenge FOREIGN KEY (challenge_id) REFERENCES challenge (id),
    CONSTRAINT fk_challenge_participation_member FOREIGN KEY (member_id) REFERENCES member (id),
    -- 중복·동시 참여의 최종 방어선. API는 같은 행을 되살리므로(INSERT ... ON DUPLICATE KEY UPDATE) 제약 위반이 응답까지 오지 않는다.
    CONSTRAINT uk_challenge_participation_challenge_id_member_id UNIQUE (challenge_id, member_id),
    CONSTRAINT ck_challenge_participation_quit_at CHECK (quit_at IS NULL OR quit_at >= joined_at),
    -- CH-7 내 챌린지 목록: member 기준.
    INDEX idx_challenge_participation_member_id_challenge_id (member_id, challenge_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 하루 1회 인증. 날짜는 서버의 오늘(KST)이며 요청으로 받지 않는다. 메모·사진은 본인 API(CH-8~CH-11)에서만 내려간다.
CREATE TABLE challenge_checkin (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    participation_id BIGINT       NOT NULL,
    checkin_date     DATE         NOT NULL COMMENT '인증한 날(KST). 서버가 정한다',
    memo             VARCHAR(200) NULL COMMENT '유니코드 코드포인트 최대 200자. 공백만이면 저장하지 않는다(NULL)',
    image_key        VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL COMMENT '인증 사진의 비공개 저장소(app.post-image) 객체 키. 서버가 다시 인코딩한 JPEG. NULL이면 사진 없음',
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_challenge_checkin_participation FOREIGN KEY (participation_id) REFERENCES challenge_participation (id),
    -- 같은 날 두 번째 인증(ALREADY_CHECKED_IN)의 최종 방어선. 인증 수 COUNT와 CH-8 목록(날짜 내림차순)도 이 인덱스를 쓴다.
    CONSTRAINT uk_challenge_checkin_participation_id_checkin_date UNIQUE (participation_id, checkin_date),
    -- 이미지 정리 작업의 참조 확인(키 하나로 조회)용.
    INDEX idx_challenge_checkin_image_key (image_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 대표 이미지·인증 사진 객체 삭제 대기열. 교체·삭제·탈퇴·챌린지 삭제로 연결이 끊긴 객체를 커밋 뒤 지우고, 실패하면 남겨 작업자가 다시 시도한다.
-- profile_image_cleanup·post_image_cleanup과 분리한다: 저장소 두 곳(PUBLIC = app.image, PRIVATE = app.post-image)과 참조 판정(challenge, challenge_checkin)이 다르다.
-- FK는 두지 않는다. 정리 기록은 챌린지·회원 상태와 무관하게 객체가 지워질 때까지 남는다.
CREATE TABLE challenge_image_cleanup (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    storage         VARCHAR(10)  NOT NULL COMMENT 'PUBLIC(대표 이미지, ImageStorage) 또는 PRIVATE(인증 사진, PostImageStorage)',
    object_key      VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '저장소의 객체 키',
    attempts        INT          NOT NULL COMMENT '삭제를 시도하려고 가져간 횟수. 0이면 아직 시도 전',
    next_attempt_at DATETIME(6)  NOT NULL COMMENT '다음 처리 가능 시각(KST). 가져갈 때 임대 시각으로 미룬다',
    last_error      VARCHAR(255) NULL COMMENT '마지막 실패 종류(예외 클래스명). 자격 증명·응답 본문은 넣지 않는다',
    created_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_challenge_image_cleanup_object_key UNIQUE (object_key),
    CONSTRAINT ck_challenge_image_cleanup_storage CHECK (storage IN ('PUBLIC', 'PRIVATE')),
    CONSTRAINT ck_challenge_image_cleanup_attempts CHECK (attempts >= 0),
    INDEX idx_challenge_image_cleanup_next_attempt_at (next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612101000__create_watch_group.sql =====
-- 출하 전 시세 지켜보기 (SCRUM-118, 계약 docs/watch/shipment-watch-contract.md v1 WG-1~WG-8, 과제 명세 F1301~F1305 대응, 41-6 DB 네이밍)
-- W06 member(V202611301000), 가격 지역·품목(V202612011700)에 의존한다.
--
-- 삭제·보관 정책:
--  * 모든 FK는 ON DELETE/ON UPDATE 절을 쓰지 않는다(InnoDB 기본 = 거부). CASCADE로 데이터가 조용히 사라지지 않는다.
--  * 그룹 삭제(WG-5)는 같은 트랜잭션에서 항목을 먼저 hard delete한 뒤 그룹을 hard delete한다. 다른 그룹은 건드리지 않는다.
--  * 회원 탈퇴 시 관찰 데이터 처리는 후속 결정이다(계약 9장). member 행은 soft delete라 FK는 그대로 남는다.
-- 시세 비교 상태(UP·DOWN 등)는 저장하지 않고 조회할 때 price_daily_actual의 TRADED 행으로 계산한다. 기준가만 등록 시점에 고정해 저장한다.
-- 시간 컬럼은 KST DATETIME(6), 날짜 컬럼은 KST 달력 날짜(DATE)이며 값은 애플리케이션이 채운다(DEFAULT 없음, W06과 동일).

-- 행 하나 = 회원 한 명의 관찰 그룹. 회원 1명만 보고 고친다(다른 회원 요청은 404).
CREATE TABLE watch_group (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    member_id  BIGINT      NOT NULL COMMENT '소유 회원',
    name       VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL
        COMMENT '앞뒤 공백을 제거한 이름, 유니코드 코드포인트 1~30자. 같은 회원 안에서 대소문자 구분 유일',
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL COMMENT '이름 변경과 항목 추가·수정·제거 때 갱신. WG-1 정렬 기준',
    PRIMARY KEY (id),
    CONSTRAINT fk_watch_group_member FOREIGN KEY (member_id) REFERENCES member (id),
    -- 같은 이름(WATCH_GROUP_NAME_DUPLICATED)의 최종 방어선. 동시 요청의 위반은 API가 409로 바꾼다.
    CONSTRAINT uk_watch_group_member_id_name UNIQUE (member_id, name),
    CONSTRAINT ck_watch_group_name_not_blank CHECK (name <> ''),
    -- WG-1 목록: 회원 기준, updated_at 내림차순 → id 내림차순.
    INDEX idx_watch_group_member_id_updated_at_id (member_id, updated_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- 행 하나 = 그룹 안의 출하 건 하나. 시세 계열 (region_id, item_id)과 출하 예정일. 품목·지역은 바꾸지 않는다(제거 후 다시 추가).
CREATE TABLE watch_item (
    id              BIGINT         NOT NULL AUTO_INCREMENT,
    group_id        BIGINT         NOT NULL,
    region_id       BIGINT         NOT NULL,
    item_id         BIGINT         NOT NULL COMMENT 'price_item.id = API itemId(품목·품종·등급·단위 조합, D17)',
    ship_date       DATE           NOT NULL COMMENT '출하 예정일(KST). 입력 범위는 API가 오늘~오늘+365일로 검증',
    label           VARCHAR(20)    NULL COMMENT '선택 메모. 앞뒤 공백 제거 후 1~20자, 빈 값은 NULL로 저장',
    base_price      DECIMAL(14, 4) NULL
        COMMENT '등록 때 서버가 고른 기준가: price_date <= 등록일(KST)인 가장 최근 TRADED 행의 저장 가격. 없으면 NULL. 수정(WG-7)으로 바뀌지 않는다',
    base_price_date DATE           NULL COMMENT '기준가의 관측일(price_daily_actual.price_date). base_price와 함께 NULL 또는 값',
    created_at      DATETIME(6)    NOT NULL,
    updated_at      DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_watch_item_group FOREIGN KEY (group_id) REFERENCES watch_group (id),
    CONSTRAINT fk_watch_item_price_region FOREIGN KEY (region_id) REFERENCES price_region (id),
    CONSTRAINT fk_watch_item_price_item FOREIGN KEY (item_id) REFERENCES price_item (id),
    -- 같은 그룹의 같은 (지역, 품목, 출하일)(WATCH_ITEM_DUPLICATED)의 최종 방어선. 그룹 상세의 항목 조회도 이 인덱스의 group_id를 쓴다.
    CONSTRAINT uk_watch_item_group_id_region_id_item_id_ship_date UNIQUE (group_id, region_id, item_id, ship_date),
    CONSTRAINT ck_watch_item_base_price CHECK (
        (base_price IS NULL AND base_price_date IS NULL)
        OR (base_price IS NOT NULL AND base_price > 0 AND base_price_date IS NOT NULL)),
    CONSTRAINT ck_watch_item_label_not_blank CHECK (label IS NULL OR label <> ''),
    INDEX idx_watch_item_region_id_item_id (region_id, item_id),
    INDEX idx_watch_item_item_id (item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;

-- ===== V202612111000__add_service_price_items.sql =====
-- 서비스 가격 품목 10종 추가 (SCRUM-124). 기존 101·102(V202612051000)와 지역 14곳은 건드리지 않는다. 상세·ID 규칙: docs/db/price.md §3.3.
-- 원천 코드·단위 근거: agrihungry-ml docs/scrum121-item-expansion.md 9장·config/kamis_service_catalog.json(scrum121-service-items-v1).
-- product_name·variety_name은 화면 표시용 이름이며 원천 응답의 품목명·품종명과 다를 수 있다(적재는 코드·단위로만 대조한다).
-- KAMIS 품종 명칭(밤, 적, 수입, 국산, 무세척)은 흔한 낱말이라 품종 이름으로 쓰지 않는다: 이름 해석이 품종 이름도 받아 "밤"이 고구마로 이어진다.
-- 제공 조합은 이 파일이 아니라 src/main/resources/price/service-actual-list.json(service-actual-v3)이 정한다. 가격 행은 넣지 않는다.
--
-- ID는 환경마다 같아야 하므로 명시한다(105~114). 103·104는 2단계(배추·무) 예약으로 남긴다. 충돌 처리는 기존 규칙과 같다:
-- INSERT IGNORE·ON DUPLICATE KEY UPDATE를 쓰지 않으며, 같은 ID나 같은 품목 코드·단위의 행이 이미 있으면 마이그레이션이 실패하고
-- 아무 행도 남지 않는다(ALTER TABLE 같은 암묵 커밋 문장이 없어 한 INSERT가 통째로 되돌려진다).
-- AUTO_INCREMENT는 다시 올리지 않는다: V202612051000이 이미 1000으로 올렸고, 명시 ID(105~114)의 INSERT는 그 값을 바꾸지 않는다.
-- 시각은 KST 벽시계(UTC + 9시간).

INSERT INTO price_item (id, category_code, product_code, variety_code, grade_code, unit, product_name, variety_name,
                        grade_name, active, created_at, updated_at)
VALUES
    (105, '400', '418', '02', '04', '100g', '바나나', '바나나', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (106, '200', '258', '01', '04', '1kg', '깐마늘', '깐마늘', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (107, '200', '232', '01', '04', '1kg', '당근', '당근', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (108, '200', '225', '00', '04', '1kg', '토마토', '토마토', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (109, '100', '151', '00', '04', '1kg', '고구마', '밤고구마', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (110, '200', '246', '00', '04', '1kg', '대파', '대파', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (111, '200', '213', '00', '04', '100g', '시금치', '시금치', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (112, '200', '242', '03', '04', '100g', '청양고추', '청양고추', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (113, '200', '214', '01', '04', '100g', '상추', '적상추', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR),
    (114, '300', '316', '00', '04', '150g', '팽이버섯', '팽이버섯', '상품', TRUE,
     UTC_TIMESTAMP(6) + INTERVAL 9 HOUR, UTC_TIMESTAMP(6) + INTERVAL 9 HOUR);

-- ===== V202612111500__create_subscription.sql =====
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

-- ===== V202612141000__create_subscription_notice.sql =====
-- 구독 결제 실패 안내 메일(SCRUM-129). 계약은 docs/subscription/subscription-contract.md 4.1.2.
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

-- ===== V202612151000__add_member_purged_at.sql =====
-- 탈퇴 회원 개인정보 정리(SCRUM-143, docs/db/member-withdrawal-purge.md). 정리를 마친 시각을 남긴다.
-- NULL = 아직 정리하지 않음. 기존 행은 모두 NULL이며 이 마이그레이션은 어떤 데이터도 지우거나 바꾸지 않는다.
-- NULL 허용 컬럼이므로 이 컬럼을 모르는 이전 앱의 INSERT·UPDATE도 그대로 동작한다.
ALTER TABLE member
    ADD COLUMN purged_at DATETIME(6) NULL COMMENT '탈퇴 뒤 개인정보를 지운 시각(KST). NULL이면 아직 지우지 않음',
    ADD INDEX idx_member_status_purged_at_withdrawn_at (status, purged_at, withdrawn_at);

-- ===== V202612231000__drop_price_source_market_observed_dates.sql =====
-- SCRUM-175: price_source_market의 first_observed_date·last_observed_date와 둘의 순서 CHECK를 지운다.
-- 두 컬럼은 채우는 코드도 읽는 코드도 없었다. 관측일이 필요해지면 원본 행에서 계산한다(docs/db/price.md §4).
--
-- 값이 있으면 지우지 않고 멈춘다: 아래 CHECK를 거는 ALTER는 기존 행을 검사하므로, 두 컬럼 가운데 하나라도 NULL이 아닌 행이
-- 있으면 ERROR 3819로 실패하고 뒤의 DROP은 실행되지 않는다. 걸린 뒤에는 새 값도 쓸 수 없다.
-- 실패했을 때의 복구 절차: docs/deployment/SCRUM-175-drop-observed-dates.md
ALTER TABLE price_source_market
    ADD CONSTRAINT ck_price_source_market_observed_unused CHECK (
        first_observed_date IS NULL AND last_observed_date IS NULL);

ALTER TABLE price_source_market
    DROP CHECK ck_price_source_market_observed_unused,
    DROP CHECK ck_price_source_market_observed,
    DROP COLUMN first_observed_date,
    DROP COLUMN last_observed_date;

-- ===== V202612231800__add_post_view_count.sql =====
-- SCRUM-175: 글의 누적 조회수를 post에 저장한다. 이전에는 post_daily_view 행 수였으므로 지난 조회 기록을 지울 수 없었다.
-- 앱은 조회 기록이 새로 들어간 트랜잭션에서만 1 올린다(docs/db/community.md §7.2). 기록을 지우는 작업은 여기에 없다.
--
-- 채운 뒤 이 컬럼을 올리지 않는 이전 앱이 조회를 기록하면 그만큼 어긋난다. 그런 구간이 있었고 조회 기록을 지운 적이 없으면
-- 아래 UPDATE를 다시 실행해 맞춘다. 기록을 지운 뒤에는 실행하지 않는다(조회수가 줄어든다).
ALTER TABLE post
    ADD COLUMN view_count BIGINT NOT NULL DEFAULT 0 COMMENT '누적 조회수. 조회 기록이 새로 들어갈 때 1 올리며 기록을 지워도 줄지 않는다',
    ADD CONSTRAINT ck_post_view_count CHECK (view_count >= 0);

UPDATE post p SET p.view_count = (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id);

-- ===== V202612232000__add_idempotency_key.sql =====
-- SCRUM-176: 새 글·새 댓글 요청의 Idempotency-Key를 저장해 같은 요청이 다시 와도 한 번만 만든다.
-- 헤더 없이 만든 행과 기존 행은 NULL이며 UNIQUE는 NULL의 중복을 허용한다. 키는 회원별이고 대소문자를 구분한다(ascii_bin).
-- 글과 댓글은 서로 다른 테이블이라 키 공간도 서로 다르다.
ALTER TABLE post
    ADD COLUMN idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '작성 요청의 Idempotency-Key. 헤더가 없었으면 NULL',
    ADD CONSTRAINT uk_post_member_idempotency_key UNIQUE (member_id, idempotency_key);

ALTER TABLE comment
    ADD COLUMN idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '작성 요청의 Idempotency-Key. 헤더가 없었으면 NULL',
    ADD CONSTRAINT uk_comment_member_idempotency_key UNIQUE (member_id, idempotency_key);
