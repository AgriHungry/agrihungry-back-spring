# SCRUM-175 글 누적 조회수 컬럼: 운영 반영 절차

`V202612231800__add_post_view_count`는 `post.view_count`와 CHECK `ck_post_view_count`를 더하고(`ALTER`), 그 값을 `post_daily_view`의 행 수로 채운다(`UPDATE`). 새 이미지의 앱이 기동하면서 Flyway가 적용한다. 이 절차는 운영 DB에서 실행한 적이 없다.

계정 이름·비밀번호는 여기에 적지 않는다. SQL은 DB 관리 계정으로 `agrihungry` 스키마에서 실행한다.

## 1. 반영 전 확인

DDL과 전체 글 `UPDATE`이므로 반영 전에 기존 백업 절차로 덤프를 받는다.

## 2. 반영

평소 배포와 같다. 앱이 기동하면 Flyway가 적용한다. 확인:

```sql
SELECT success FROM flyway_schema_history WHERE version = '202612231800';  -- 1

-- 반영 직후 0이어야 한다. 조회 기록을 지운 뒤에는 0이 아닌 것이 정상이다.
SELECT COUNT(*) FROM post p
 WHERE p.view_count <> (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id);
```

## 3. 마이그레이션이 실패하면

MySQL은 DDL을 트랜잭션으로 되돌리지 않는다. `ALTER`는 됐고 `UPDATE`가 실패하면(잠금 대기 시간 초과 등) 컬럼과 CHECK가 남고 `flyway_schema_history`에 실패 행이 생긴다. 지우기 전에는 다음 기동도 실패한다.

1. `SHOW CREATE TABLE post;`로 컬럼이 더해졌는지 본다. 있으면 `ALTER TABLE post DROP CHECK ck_post_view_count, DROP COLUMN view_count;`(`ALTER` 자체가 실패했으면 컬럼이 없으므로 건너뛴다).
2. `DELETE FROM flyway_schema_history WHERE version = '202612231800' AND success = 0;`
3. 다시 배포한다.

이 복구는 `PostViewCountMigrationTest`가 `UPDATE`를 실패시켜 확인한다.

## 4. 이전 이미지로 되돌렸다가 다시 올릴 때

이전 이미지의 앱은 조회를 `post_daily_view`에만 기록하고 `view_count`를 올리지 않는다(이전 이미지를 새 스키마에서 기동하는 시험은 하지 않았다). 그 구간의 조회가 누적 컬럼에서 빠지므로, 새 이미지를 다시 올린 뒤 백필을 한 번 다시 실행한다.

```sql
UPDATE post p SET p.view_count = (SELECT COUNT(*) FROM post_daily_view v WHERE v.post_id = p.id);
```

- **조회 기록을 지운 적이 없을 때만 실행한다.** 지운 뒤에 실행하면 조회수가 줄어든다.
- 조회가 적은 때에 실행한다. 실행과 겹친 조회가 빠지는지는 시험하지 않았다.

`post_daily_view`에 행을 직접 넣는 SQL(시연·보정용 데이터 등)을 돌린 뒤에도 같은 `UPDATE`가 필요하다. 조건도 같다. 앱을 거치지 않은 행은 `view_count`를 올리지 않는다.
