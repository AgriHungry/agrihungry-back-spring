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
