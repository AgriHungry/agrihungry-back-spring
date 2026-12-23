# SCRUM-175 관측일 컬럼 삭제: 운영 반영 절차

`V202612231000__drop_price_source_market_observed_dates`는 `price_source_market`의 `first_observed_date`·`last_observed_date`와 CHECK `ck_price_source_market_observed`를 지운다. 새 이미지의 앱이 기동하면서 Flyway가 적용한다. 이 절차는 운영 DB에서 실행한 적이 없다(로컬 MySQL 8.4 컨테이너에서만 확인).

계정 이름·비밀번호는 여기에 적지 않는다. SQL은 DB 관리 계정으로 `agrihungry` 스키마에서 실행한다.

## 1. 반영 전 확인

```sql
-- 둘 다 0이어야 한다. 0이 아니면 반영하지 않고 값의 출처부터 확인한다.
SELECT COUNT(first_observed_date), COUNT(last_observed_date) FROM price_source_market;

-- 지울 컬럼에 컬럼 단위 권한이 있는지. 행이 없으면 4장은 할 일이 없다.
SELECT User, Host, Column_name, Column_priv
  FROM mysql.columns_priv
 WHERE Db = 'agrihungry' AND Table_name = 'price_source_market';
```

이 저장소의 운영 구성은 적재기도 앱 계정(스키마 전체 권한)을 쓰므로 컬럼 단위 권한이 없을 것으로 예상한다(운영 DB 미확인). [price.md](../db/price.md) §7의 ML 전용 계정을 따로 만들었다면 행이 나온다.

DDL이므로 반영 전에 기존 백업 절차로 덤프를 받는다.

## 2. 반영

평소 배포와 같다. 앱이 기동하면 Flyway가 적용한다.

- 지운 뒤에도 이전 이미지의 앱은 두 컬럼을 읽거나 쓰지 않는다. 이전 이미지로 되돌릴 때 컬럼을 다시 만들 필요는 없다(이전 이미지를 새 스키마에서 기동하는 시험은 이 작업에서 하지 않았다).
- 확인: `SHOW CREATE TABLE price_source_market;`에 두 컬럼이 없고, `flyway_schema_history`의 `202612231000`이 `success = 1`이다.

## 3. 마이그레이션이 실패하면

값이 있으면 첫 문장이 `ERROR 3819 ... ck_price_source_market_observed_unused is violated`로 실패하고 앱이 기동하지 않는다. 이때 컬럼과 값은 그대로다. MySQL은 DDL을 트랜잭션으로 되돌리지 않으므로 `flyway_schema_history`에 실패 행이 남고, 지우기 전에는 다음 기동도 실패한다.

1. 값을 확인하고, 버려도 되는지 정한다. 버리기로 했을 때만 `UPDATE price_source_market SET first_observed_date = NULL, last_observed_date = NULL;`
2. 두 번째 `ALTER`에서 실패한 경우(잠금 대기 시간 초과 등)에는 첫 문장의 CHECK가 남아 있다. `SHOW CREATE TABLE`로 확인하고 있으면 `ALTER TABLE price_source_market DROP CHECK ck_price_source_market_observed_unused;`
3. `DELETE FROM flyway_schema_history WHERE version = '202612231000' AND success = 0;`
4. 다시 배포한다. 값을 남기기로 했다면 3까지 한 뒤(2 포함) 이전 이미지를 다시 띄운다.

## 4. 남은 컬럼 권한 지우기 (1장의 조회에 행이 있을 때만)

컬럼을 지워도 MySQL은 그 컬럼의 권한 항목을 지우지 않는다. 마이그레이션은 실패하지 않고 그 계정의 조회·등록도 그대로 되지만, `SHOW GRANTS`에 없는 컬럼이 남고 나중에 같은 이름의 컬럼을 만들면 권한이 되살아난다. 반영이 성공한 것을 확인한 뒤, 조회에 나온 계정·컬럼만 적어 회수한다.

```sql
REVOKE UPDATE (first_observed_date, last_observed_date, updated_at)
    ON agrihungry.price_source_market FROM '<계정>'@'<호스트>';
```

- `updated_at`도 함께 회수한다. 시장 행을 고치는 일이 없어 ML 계정의 최소 권한은 `SELECT, INSERT`다(price.md §7).
- 컬럼을 지운 뒤에도 위 `REVOKE`는 된다. 반대로 없는 컬럼에 대한 `GRANT`는 `ERROR 1054`로 실패하므로, 두 컬럼이 들어간 기존 `GRANT` 문은 다시 쓰지 않는다.
- 1장의 `mysql.columns_priv` 조회를 다시 실행해 행이 없는지 확인한다.
