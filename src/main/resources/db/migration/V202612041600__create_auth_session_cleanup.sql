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
