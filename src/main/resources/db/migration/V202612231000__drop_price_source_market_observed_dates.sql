-- SCRUM-175: price_source_market의 first_observed_date·last_observed_date와 둘의 순서 CHECK를 지운다.
-- 두 컬럼은 채우는 코드도 읽는 코드도 없었다. 관측일이 필요해지면 원본 행에서 계산한다(docs/db/price.md §4).
--
-- 값이 있으면 지우지 않고 멈춘다: 아래 CHECK를 거는 ALTER는 기존 행을 검사하므로, 두 컬럼 가운데 하나라도 NULL이 아닌 행이
-- 있으면 ERROR 3819로 실패하고 뒤의 DROP은 실행되지 않는다. 걸린 뒤에는 새 값도 쓸 수 없다.
-- 실패했을 때의 복구 절차: docs/deployment/SCRUM-175-drop-observed-dates.md
ALTER TABLE price_source_market
    ADD CONSTRAINT ck_price_source_market_observed_unused CHECK (
        first_observed_date IS NULL AND last_observed_date IS NULL);

ALTER TABLE price_source_market
    DROP CHECK ck_price_source_market_observed_unused,
    DROP CHECK ck_price_source_market_observed,
    DROP COLUMN first_observed_date,
    DROP COLUMN last_observed_date;
