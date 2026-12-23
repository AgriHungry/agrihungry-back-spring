-- SCRUM-176: 새 글·새 댓글 요청의 Idempotency-Key를 저장해 같은 요청이 다시 와도 한 번만 만든다.
-- 헤더 없이 만든 행과 기존 행은 NULL이며 UNIQUE는 NULL의 중복을 허용한다. 키는 회원별이고 대소문자를 구분한다(ascii_bin).
-- 글과 댓글은 서로 다른 테이블이라 키 공간도 서로 다르다.
ALTER TABLE post
    ADD COLUMN idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '작성 요청의 Idempotency-Key. 헤더가 없었으면 NULL',
    ADD CONSTRAINT uk_post_member_idempotency_key UNIQUE (member_id, idempotency_key);

ALTER TABLE comment
    ADD COLUMN idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '작성 요청의 Idempotency-Key. 헤더가 없었으면 NULL',
    ADD CONSTRAINT uk_comment_member_idempotency_key UNIQUE (member_id, idempotency_key);
