-- 생성형 AI 사용량 기록 (SCRUM-106, 18 AI 농사 도우미 기획 5.1, docs/ai/README.md)
-- 행 하나 = 회원의 질문 하나(도구 반복으로 모델을 여러 번 불러도 한 행). 토큰 수는 그 합이다.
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
    status             VARCHAR(20)  NOT NULL COMMENT 'SUCCESS, QUOTA_EXCEEDED, TIMEOUT, UNAVAILABLE, TOOL_LIMIT, ERROR',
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
        CHECK (status IN ('SUCCESS', 'QUOTA_EXCEEDED', 'TIMEOUT', 'UNAVAILABLE', 'TOOL_LIMIT', 'ERROR')),
    CONSTRAINT ck_ai_usage_log_amounts CHECK (input_tokens >= 0 AND output_tokens >= 0 AND duration_ms >= 0),
    INDEX idx_ai_usage_log_member_id_created_at (member_id, created_at),
    INDEX idx_ai_usage_log_content_created_at (content_created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
