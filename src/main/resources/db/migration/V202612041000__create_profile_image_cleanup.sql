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
