-- 생성형 AI 사용량 기록의 상태에 INVALID_RESPONSE를 더한다 (SCRUM-107, docs/ai/README.md §7)
-- INVALID_RESPONSE = 답은 받았지만 기능이 요구한 형식이 아니어서 버린 질문.
-- CHECK만 바꾼다. 기존 다섯 값은 그대로 허용하므로 기존 행이 통과하고, 이전 애플리케이션으로 되돌려도 그 쓰기가 막히지 않는다.
-- status 열의 설명(COMMENT)은 처음 다섯 값 그대로다. 허용 값은 이 CHECK가 정한다.
ALTER TABLE ai_usage_log
    DROP CHECK ck_ai_usage_log_status,
    ADD CONSTRAINT ck_ai_usage_log_status
        CHECK (status IN ('SUCCESS', 'TIMEOUT', 'UNAVAILABLE', 'TOOL_LIMIT', 'INVALID_RESPONSE', 'ERROR'));
