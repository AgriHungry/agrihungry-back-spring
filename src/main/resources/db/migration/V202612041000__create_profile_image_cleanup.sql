-- 프로필 이미지 객체 삭제 대기열 (35 API 명세 v2 §2 M-3·M-4, D11 실패 복구)
-- 교체·해제는 DB 연결 해제와 이 행의 INSERT를 한 트랜잭션으로 커밋하고, 저장소 삭제는 커밋 뒤에 한다. 삭제에 성공하면 행을 지우고, 실패하면 남겨 작업자가 재시도한다.
-- 게시글 이미지(post_image_cleanup)와 저장소(버킷)가 다를 수 있어 테이블을 나눈다.
-- member_id는 삭제 직전에 "그 회원의 현재 이미지가 아닌지" 확인하는 값이다. 회원 행이 파기돼도 삭제 기록은 남아야 하므로 FK를 두지 않는다.
-- 이 마이그레이션 이전에 삭제에 실패해 남은 객체는 키 기록이 없어 대상이 아니다.
CREATE TABLE profile_image_cleanup (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    member_id       BIGINT       NOT NULL COMMENT '객체를 올린 회원. 삭제 직전 참조 확인용(FK 없음)',
    object_key      VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '프로필 이미지 객체 키',
    attempts        INT          NOT NULL COMMENT '삭제를 시도하려고 가져간 횟수. 0이면 아직 시도 전',
    next_attempt_at DATETIME(6)  NOT NULL COMMENT '다음 처리 가능 시각(KST). 가져갈 때 임대 시각으로 미룬다',
    last_error      VARCHAR(255) NULL COMMENT '마지막 실패 종류(예외 클래스명). 자격 증명·응답 본문은 넣지 않는다',
    created_at      DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_profile_image_cleanup_object_key UNIQUE (object_key),
    CONSTRAINT ck_profile_image_cleanup_attempts CHECK (attempts >= 0),
    INDEX idx_profile_image_cleanup_next_attempt_at (next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
