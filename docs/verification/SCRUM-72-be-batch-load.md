# SCRUM-72 BE: ML 배치 산출물의 검증용 적재 경로

- 확인일: 2026-12-04
- 범위: ML 오프라인 배치 산출물(실측 고정 표본, 예측 산출물)을 BE 가격 스키마에 쓰는 **검증용** 경로(`com.agrihungry.price.load`)와 그 테스트.
- 서비스 적재가 아니다. 운영 DB 적재, 실제 ML 산출물·KAMIS 자료로의 실행, 운영 프로필 활성화는 하지 않았다.
- 새 마이그레이션 없음. 공개 HTTP 경로 없음. 합성 데이터만 사용했다.

## 1. 따른 계약

| 저장소 | 커밋 | 파일 (blob) |
|---|---|---|
| BE `origin/dev` | `c2705aea9a56ae92876130b6b9a0119aa69dcf97` | `docs/db/price.md` (`554041eb`), `docs/price/price-read-api.md` (`dc2a81c4`), `V202612011700__create_price.sql` (`661922ad`) |
| ML `origin/dev` | `ba001c7590801481106d21d44ef6ef74288f4e60` | `docs/price-data-contract.md` (`9c9dcdea`), `docs/price-db-adapter-mapping.md` (`a8e939bf`), `docs/price-contract-reconciliation.md` (`e8708d6b`), `docs/scrum71-offline-batch-validation.md` (`e0e175bd`), `docs/scrum72-batch-foundation.md` (`f6ad10ec`), `models/forecast_artifact.py` (`dab899c7`), `models/forecast_batch.py` (`b4e37b0f`), `preprocessing/region_daily.py` (`87c38c5a`), `preprocessing/kamis_freeze.py` (`e376305b`), `preprocessing/kamis_quality.py` (`72acefbf`) |

ML 저장소는 `git show`·`git archive`로 읽기만 했다.

## 2. 입력 형식

### 2.1 실측: ML 고정 표본(`manifest.json` + `market_rows.csv`)

ML dev는 지역·날짜 대표값 파일을 내보내지 않는다. 그래서 BE 적재기가 시장 행을 읽어 ML `region_daily.py`(`REGION_MEDIAN_V1_PROVISIONAL`, ML 표기상 실험용)의 계산과 중단 조건을 따라 모은다.

- manifest: `snapshot_schema=1`, 원천 KAMIS `periodRetailProductList`·`RETAIL`·`KRW`, `p_convert_kg_yn=N`, `market_rows.csv`의 SHA-256과 행 수가 일치해야 한다. 값은 파일의 선언이며 실제 출처를 검증하지 않는다.
- 행: `MARKET` 행, 날짜 `VALID`, 품목 식별·단위 `MATCH`, 처분 `OBSERVATION`(가격 `VALID`) 또는 `NULL_PRICE`(가격 `DASH`)만 받는다.
- 하나라도 어긋나면 고치거나 건너뛰지 않고 **입력 전체를 거부**한다.

### 2.2 예측: ML `forecast_artifact.json` (`scrum70-offline-forecast-v1`, schema 1)

ML이 `OFFLINE_PROVISIONAL_NOT_FOR_SERVICE`로 표시하며 `model_version`·`generated_at`·`interval`은 `null`이고 배치 키가 없다. 이 모양만 받는다. 하한·상한이 채워진 산출물, 검증되지 않은 horizon(1·7·14·28 밖), `target_date ≠ base_date + horizon_days`, 예측을 내지 않는 scope의 점은 거부한다. 예측 점이 하나도 없으면 배치를 만들지 않는다.

## 3. 키·날짜·단위·상태 매핑

### 3.1 실측

| ML 열 | BE | 규칙 |
|---|---|---|
| `request_country_code` | `price_region.source_region_code` → `region_id` | 카탈로그 SELECT만. 없거나 비활성이면 거부 |
| `request_category_code`·`request_item_code`·`request_kind_code`·`request_rank_code`·`unit` | `price_item` 5개 열 → `item_id` | 단위가 다르면 다른 item이므로 "카탈로그에 없음"으로 거부. 환산 없음 |
| `obs_date` | `price_date` | `YYYY-MM-DD`, 요청 기간 안 |
| `price_krw` (`VALID`) | `price` | 양의 정수 원만. 그날 유효 시장의 정확한 중앙값(짝수면 .5 가능), 반올림 없음 |
| 그날 유효 시장 ≥ 1 | `status=TRADED` | `valid_market_count`=유효 시장 수, `missing_market_count`=`-` 시장 수 |
| 그날 전부 `DASH` | `status=MISSING`, `price` NULL | 0으로 바꾸지 않음. 시장 링크 없음 |
| 원천 행이 없는 날(휴장 포함) | 행 없음 | 휴장 여부를 추정하지 않음 |
| (표현 없음) | `COLLECTION_FAILED` | 이 입력으로는 만들지 않음. 기존에 있는 행의 갱신만 지원 |
| `src_marketname`·`market_code`·`market_code_status` | `price_source_market` | `OFFICIAL_TABLE`→`CONFIRMED`(지역+코드), `UNKNOWN`→`UNKNOWN`(지역+원문 이름). 유효 가격이 있는 시장만 등록·연결 |
| (미결, ML A2) | `first_observed_date`·`last_observed_date` | NULL |
| 실행 설정 | `calc_rule_version` | 기본값 없음 |
| (미결 #5·#20) | `collection_ref` | 쓰지 않고, 기존 값은 건드리지 않음 |

### 3.2 예측

| 출처 | BE | 규칙 |
|---|---|---|
| 실행 설정 | `batch_key` (≤64) | 기본값·생성 규칙 없음 |
| `base_date` | `base_date` | |
| 실행 설정 | `model_version` (≤64) | |
| 실행 설정 | `generated_at` | KST 벽시계, 마이크로초까지. `SUCCEEDED`가 될 때만 기록 |
| 시리즈 코드·단위 | `item_id`·`region_id` | 실측과 같은 카탈로그 규칙. 점이 없는 시리즈는 조회하지 않음 |
| `target_date` | `target_date` | |
| `horizon_days` + 실행 설정 `intervals` | `prediction_interval` (≤20) | 선언하지 않은 horizon은 거부 |
| `predicted_price` | `predicted_price` | W5: 십진 표기로 읽음 → 양수 → 범위 → HALF_UP 소수 4자리 → 0이 되면 거부 |
| `lower_bound`·`upper_bound` (`null`) | NULL | 값이 있으면 거부 |

| 배치 상태 | 언제 | 같은 `batch_key` 재실행 |
|---|---|---|
| `RUNNING` | 첫 트랜잭션에서 생성 | 거부 `BATCH_KEY_NOT_RETRYABLE` |
| `SUCCEEDED` | 결과 전부와 같은 트랜잭션에서 전이 | `base_date`·`model_version`·`generated_at`·결과 집합이 같으면 쓰기 없음, 다르면 `BATCH_KEY_CONTENT_CONFLICT` |
| `FAILED` | 결과 트랜잭션 롤백 뒤 별도 트랜잭션에서 전이 | 거부. 재시도는 새 `batch_key` |

## 4. 멱등·정정·실패 처리

### 4.1 트랜잭션 경계

| 경로 | 경계 | 실패 시 |
|---|---|---|
| 실측 | 표본 하나 전체가 한 트랜잭션(새 시장 + 실측 + 시장 링크) | 전부 롤백. 일부 날짜만 남지 않음 |
| 예측 T1 | `RUNNING` 배치 INSERT·커밋 | 배치 행 없음 |
| 예측 T2 | 점 검증·변환 → 결과 INSERT → `SUCCEEDED` | 결과 전부 롤백 |
| 예측 T3 | T2 실패 때 `RUNNING` → `FAILED` | 실패하면 결과 0건의 `RUNNING`이 남음. 기록의 `batchStatus`는 `UNKNOWN`일 수 있음 |

### 4.2 실측 재실행과 정정

- 같은 입력 재실행: 어떤 행도 추가·수정하지 않는다(`updated_at` 포함).
- 기존 `TRADED`/`MISSING` 행의 상태·가격·두 시장 수·`calc_rule_version`·시장 집합 중 하나라도 다르면 `UNAPPROVED_ACTUAL_CHANGE`로 입력 전체를 거부한다. `price.md` §5.5의 **승인된 정정 경로(감사 산출물 포함)는 구현하지 않았다.**
- 같은 시장 코드에 다른 시장명이 오면 `MARKET_NAME_CHANGED_FOR_CODE`로 거부한다.
- 기존 `COLLECTION_FAILED` 행은 새 값으로 갱신한다(W2). 입력에 없는 기존 행은 그대로 둔다. DELETE는 하지 않는다.

### 4.3 실패 기록

스키마에는 실패 사유를 둘 열이 없다. 그래서 DB 밖에 남긴다.

- `report-dir`에 시도마다 `<loadId>.started.json`(DB에 손대기 전, 못 만들면 `REPORT_UNWRITABLE`로 중단)과 `<loadId>.result.json`.
- `outcome`: `SUCCEEDED`, `REJECTED`(입력·계약 검사), `FAILED`(DB 오류 `DB_ERROR`, 그 밖 `UNEXPECTED_ERROR`).
- 남기는 것: 고정 오류 코드, 위치(행 번호, 지역·품목 코드, 날짜, horizon), 실행 선언값, 입력 해시, 건수, 배치 id·상태.
- 남기지 않는 것: 가격 원값, 원인 예외와 그 메시지, 접속 정보. 던지는 예외에도 원인을 붙이지 않는다.
- 예측 배치가 실패하면 DB에는 `FAILED` 상태만, 사유는 위 파일과 로그에 있다.
- 프로세스가 중간에 죽으면 `started`만 남는다. DB 상태를 직접 확인해야 한다.

### 4.4 조회 노출

BE에는 예측 조회 API(I-4)가 없다. 부분 결과 비노출은 트랜잭션 경계와 `price.md` §6.3(W7)의 `status='SUCCEEDED'` 선택 쿼리로 확인했다. I-4를 만들 때 같은 조건이 필요하다. 실측은 기존 I-0~I-3이 읽으며, 품목은 조회 API의 허용 목록에 별도로 있어야 보인다(적재기는 허용 목록·카탈로그를 바꾸지 않는다).

## 5. 실행 방법

기본 꺼짐(`app.price.load.enabled=false`)이며 꺼져 있으면 적재 빈이 없다. `true`는 `local`·`test` 프로필(`prod` 제외)에서만 기동한다. 조회 API를 같이 켜면 두 `data-origin` 선언이 같아야 한다.

아래 값은 형식을 보이는 합성 예시이며 팀이 정한 값이 아니다.

```yaml
app:
  price:
    load:
      enabled: true
      data-origin: synthetic
      report-dir: ./build/price-load-reports
      actuals:
        snapshot-dir: ./path/to/frozen/snap_v1
        calc-rule-version: SYNTHETIC_RULE_FOR_TEST
      predictions:
        artifact: ./path/to/attempt-0001.forecast_artifact.json
        batch-key: example-batch-1
        model-version: example-model
        generated-at: "2026-11-07T09:30:00"
        intervals:
          1: EXAMPLE_DAY
          7: EXAMPLE_DAY
          14: EXAMPLE_DAY
          28: EXAMPLE_DAY
```

- 기동할 때 지정한 입력을 한 번 적재한다(실측 → 예측). `actuals`·`predictions`를 생략하면 아무것도 적재하지 않는다.
- 적재가 실패하면 기동이 실패한다. 성공하면 애플리케이션은 계속 떠 있다.
- 카탈로그(`price_region`·`price_item`)는 먼저 있어야 한다.

## 6. 테스트와 결과

### 6.1 합성 입력

`src/test/resources/price/load/ml-synthetic/`는 ML `ba001c7`을 임시 폴더에 풀어 `tests/test_offline_batch_validation.py`의 `_pipeline`(가짜 전송)을 실행해 만든 표본과 예측 산출물이다. 파일 형식은 ML 코드의 출력이고 값은 지어낸 것이다. 바이트가 manifest 해시와 같도록 `.gitattributes`에서 `-text`로 둔다. 통합 테스트의 인수 도구 대조에는 기존 `SyntheticSnapshot`에 적재기가 요구하는 열(`request_convert_kg_yn`·`request_start`·`request_end`)과 manifest 항목(`snapshot_schema`·`counts`)을 더해 썼다.

### 6.2 결과 (로컬, 2026-12-04)

| 클래스 | 컨테이너 | 건수 | 결과 | 확인한 것 |
|---|---|---|---|---|
| `ActualSnapshotReaderTest` | 없음 | 25 | 통과 | ML 표본 집계, 짝수 중앙값·UNKNOWN 시장, 행·manifest 거부 코드, CSV |
| `ForecastArtifactTest` | 없음 | 25 | 통과 | ML 산출물 읽기, W5 경계, 다른 모양 거부 |
| `PriceLoadGateTest` | 없음 | 17 | 통과 | 배포 설정에서 `prod`·`local`·`test` 모두 적재 빈 없음, `prod`에서 켜면 기동 실패, 필수 선언, 일회성 runner |
| `PriceLoadIntegrationTest` | MySQL·Redis | 11 | 통과 | 아래 |

통합 테스트 11건: 실측 최초 적재와 동일 재실행(전체 행 불변) / I-0~I-3 조회 / 정정 입력 거부(전체 불변, 기록·로그에 가격 없음) / `COLLECTION_FAILED` 갱신 / 카탈로그·단위·비활성·시장명 거부 / 실측 중간 DB 오류 롤백 후 재시도 성공 / 고정 표본 인수 도구의 대표값·API 해시 대조 / 예측 생성·동일 재실행·내용 충돌 / 거부 값 하나로 배치 `FAILED`·이전 정상 배치 유지·새 키 성공 / 결과 INSERT 중 DB 오류로 부분 결과 없음 / 카탈로그·간격 실패와 남은 `RUNNING`·지원하지 않는 산출물.

DB 오류는 테스트가 임시 CHECK 제약을 걸어 일으켰다. `spotless:check`는 통과했다.

### 6.3 실행하지 않은 것

- 전체 `mvnw verify`와 기존 통합 테스트(`SyntheticPriceAcceptanceIntegrationTest` 포함). 공유 base 클래스는 메서드 하나의 접근 제한만 `private`→`protected`로 바꿨다. PR CI에서 확인해야 한다.
- 실행 설정을 준 애플리케이션을 직접 기동하는 end-to-end 실행(runner는 mock, 설정 바인딩은 context runner, 적재는 서비스 호출로 각각 확인).
- 실제 ML 산출물, KAMIS 표본, 운영·공유 DB에서의 실행. 최소 권한 DB 계정으로의 실행.
- 동시 실행, 대량 입력, 성능.

## 7. 미정·미구현·남은 위험

| 항목 | 지금 동작 |
|---|---|
| 공통 품목 ID, 운영 제공 목록, 카탈로그 등록 | 적재기는 원천 코드로 조회만. 등록 절차 없음 |
| `calc_rule_version` 서비스 값(#4) | 실행 설정. `REGION_MEDIAN_V1_PROVISIONAL`을 확정한 것이 아님 |
| `batch_key` 규칙(A6), 재시도·남은 `RUNNING` 정리(#16) | 실행 설정. 재사용 거부, 자동 정리 없음 |
| `model_version`(M6), `prediction_interval`(M7), `generated_at` | 실행 설정 |
| `base_date`와 목표일의 서비스 의미(#10) | `target_date = base_date + horizon_days` 일치만 확인 |
| 수집 시각(`collectedAt`)·`collection_ref` 저장 위치(#5·#20) | 저장하지 않음. 조회 `collectedAt`은 계속 `null` |
| 시장 관측일(ML A2) | NULL |
| 비활성 카탈로그에 쓰기(#17) | 거부 |
| 승인된 실측 정정(§5.5) | 미구현. 값이 바뀐 입력은 거부되므로 정정이 필요한 자료는 적재할 수 없음 |
| 수집 실패 입력 | ML 산출물에 날짜별 실패 표현이 없어 `COLLECTION_FAILED`를 만들지 않음 |
| 예측이 전혀 없는 실행, 예측 구간(하한·상한) | 거부 |
| 동시 적재 | 유일 키 외의 설계 없음. 겹치면 한쪽이 `DB_ERROR`·`BATCH_KEY_IN_USE`로 실패할 수 있으며 검증하지 않음 |
| T2 커밋 결과가 불명확한 오류 | 기록은 실패인데 배치는 `SUCCEEDED`일 수 있음. 기록의 `batchStatus`(DB 재조회)를 확인 |
| 운영 적재 | `prod`에서 켤 수 없음. 서비스 적재 전에 위 항목 결정이 필요 |
