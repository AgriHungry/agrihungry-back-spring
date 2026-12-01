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
