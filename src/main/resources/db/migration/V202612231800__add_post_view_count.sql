-- SCRUM-175: 글의 누적 조회수를 post에 저장한다. 이전에는 post_daily_view 행 수였으므로 지난 조회 기록을 지울 수 없었다.
-- 앱은 조회 기록이 새로 들어간 트랜잭션에서만 1 올린다(docs/db/community.md §7.2). 기록을 지우는 작업은 여기에 없다.
--
-- 채운 뒤 이 컬럼을 올리지 않는 이전 앱이 조회를 기록하면 그만큼 어긋난다. 그런 구간이 있었고 조회 기록을 지운 적이 없으면
-- 아래 UPDATE를 다시 실행해 맞춘다. 기록을 지운 뒤에는 실행하지 않는다(조회수가 줄어든다).
ALTER TABLE post
    ADD COLUMN view_count BIGINT NOT NULL DEFAULT 0 COMMENT '누적 조회수. 조회 기록이 새로 들어갈 때 1 올리며 기록을 지워도 줄지 않는다',
    ADD CONSTRAINT ck_post_view_count CHECK (view_count >= 0);

UPDATE post p SET p.view_count = (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id);
