# SCRUM-72 BE: ML 배치 산출물의 적재 경로(검증용 + 운영 실측 적재)

> 후속 결과 (2026-12-23 기준): 현재 운영 절차는 9장의 일회성 컨테이너 방식(`deploy/compose.price-load-once.yaml`)이다. 9장의 명령·환경 변수·종료 코드는 `deploy/`와 `PriceLoadGate`·`PriceLoadRunOnce` 코드와 같다. 운영 일일 배치(매일 10:00 KST)는 이 방식으로 실측을 적재한 뒤 같은 이미지의 일회성 컨테이너로 예측을 적재한다([예측 적재](SCRUM-122-service-forecast-load.md) 1.3, [가격 조회 API](../price/price-read-api.md)). 아래 4.4의 "I-4 없음"과 9.5 끝의 "예약 실행·예측 적재는 범위 밖"은 작성 시점의 기록이고, 8장 방식은 계속 권장하지 않는다.

- 확인일: 2026-12-04
- 범위: ML 오프라인 배치 산출물(실측 고정 표본, 예측 산출물)을 BE 가격 스키마에 쓰는 **검증용** 경로(`com.agrihungry.price.load`)와 그 테스트.
- 서비스 적재(지속 수집)가 아니다. 2026-12-04 시점에는 운영 DB 적재, 실제 ML 산출물·KAMIS 자료로의 적재 실행, 운영 설정 반영을 하지 않았다(이후는 아래 2026-12-07 항목).
- 2026-12-05 추가: `prod`에서 **실측만 한 번** 적재할 수 있는 좁은 경로와 제공 목록 적재 범위(5.1·5.2·8장). 사용자(고경민)가 같은 날 이 경로를 승인했다. 아래 1~4·6.1~6.3장은 2026-12-04 기록이다.
- 2026-12-06 추가(SCRUM-80): 서비스를 끄지 않고 **적재만 하고 스스로 끝나는** 실행 방식 `app.price.load.exit-after-load=true`와 일회성 컨테이너 `compose.price-load-once.yaml`(9장, 권장). 게이트 조건·적재 규칙은 바뀌지 않았다. 예약 실행·수집·알림은 이 문서의 범위가 아니다.
- 새 마이그레이션 없음. 공개 HTTP 경로 없음. 이 문서에 적힌 테스트는 합성 데이터만 사용했다.
- 2026-12-11 변경(SCRUM-122): `prod`에서 **운영 참고용 예측**(v2 머리 하나)도 적재할 수 있다. 이 문서의 "예측 적재는 `prod`에서 불가·거부" 서술(5.1·7·8.1·9.5·10장)은 그 전의 기록이며 현재 규칙은 5.1 표와 [`SCRUM-122-service-forecast-load.md`](SCRUM-122-service-forecast-load.md)다. 실측 전용 호출은 바뀌지 않았다.
- 2026-12-07 추가(SCRUM-94): 실제 KAMIS 표본의 격리 적재(9장 방식)와 I-0~I-3 대조, 운영 적재 현황(마스터 확인)은 [`SCRUM-94-real-sample-load-evidence.md`](SCRUM-94-real-sample-load-evidence.md)에 있다.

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
| 실행 설정 | `calc_rule_version` | 기본값 없음. 서비스 이름은 `REGION_MEDIAN_V1`(2026-12-05 결정) |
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

BE에는 예측 조회 API(I-4)가 없다(후속: I-4는 이후 SCRUM-46에서 추가돼 현재 운영에서 제공한다. [가격 조회 API](../price/price-read-api.md)). 부분 결과 비노출은 트랜잭션 경계와 `price.md` §6.3(W7)의 `status='SUCCEEDED'` 선택 쿼리로 확인했다. I-4를 만들 때 같은 조건이 필요하다. 실측은 기존 I-0~I-3이 읽으며, 품목은 조회 API의 허용 목록에 별도로 있어야 보인다(적재기는 허용 목록·카탈로그를 바꾸지 않는다).

## 5. 실행 방법

기본 꺼짐(`app.price.load.enabled=false`)이며 꺼져 있으면 적재 빈이 없다. `true`는 `local`·`test` 프로필, 또는 5.1의 조건을 모두 갖춘 `prod`에서만 기동한다. 조회 API를 같이 켜면 두 `data-origin` 선언이 같아야 한다.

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
- 적재가 실패하면 기동이 실패한다. 성공하면 애플리케이션은 계속 떠 있다. `app.price.load.exit-after-load=true`(9장)이면 적재 뒤 프로세스가 스스로 끝나고 서비스용 일은 하지 않는다. 이 값이 꺼져 있으면(기본) 동작은 이전과 같다.
- 카탈로그(`price_region`·`price_item`)는 먼저 있어야 한다.

### 5.1 `prod`의 켜기 조건 (운영 실측 적재)

`prod` 프로필이 있으면(`prod,test` 등 포함) 아래를 **모두** 만족해야 한다. 하나라도 어기면 기동 실패이며 메시지에 어긴 조건을 적는다(`PriceLoadGate`).

| 설정 | 조건 | 이유 |
|---|---|---|
| `app.price.load.data-origin` | `kamis` | |
| `app.price.load.predictions.*` | 없거나 v2 머리 `manifest` 하나(값 있음). v1 키가 하나라도 있으면 거부(값이 비어 있어도, 밑줄 표기 환경 변수여도). 게이트를 지나와도 runner가 `PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION`으로 실측까지 적재하지 않는다. 몸통이 실험용이면 `OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION` | 운영은 참고용 산출물만(SCRUM-122) |
| `app.price.load.actuals.scope` | `service-list` 명시 | 운영 카탈로그에 없는 계열을 싣지 않는다 |
| 저장소의 제공 목록 | `approval_status=approved` | |
| `app.price.load.production-approval` | 운영 적재를 승인한 날짜나 식별자. 앞뒤 공백 없는 1~64자, `true`·`false` 제외 | `local`용 설정이 실수로 `prod`에 실려 켜지는 것을 막는다. 적재 기록의 `productionApproval`에 남는다. 값의 진위는 앱이 확인하지 않는다 |

`local`·`test`는 이 값들을 요구하지 않으며 `production-approval`을 읽지 않는다.

**게이트는 적재 횟수를 세지 않는다.** 위 조건이 맞으면 몇 번이든 기동 때마다 적재한다("일회성"은 코드가 강제하는 성질이 아니다). 같은 입력의 재적재는 무변경이고 값이 다른 입력은 `UNAPPROVED_ACTUAL_CHANGE`로 거부되지만(4.2), 반복 실행 자체는 운영 절차(승인 값 지정, `result.json` 확인, 예약 실행의 판정)로 통제한다.

### 5.2 실측 적재 범위 (`app.price.load.actuals.scope`)

| 값 | 동작 |
|---|---|
| `all`(없으면 기본) | 표본의 모든 계열(이전과 같음) |
| `service-list` | 제공 목록의 활성 조합(지역 코드 × 품목 원천 코드 4개 + 단위, 정확 일치)에 있는 계열만. 나머지는 카탈로그 조회·시장 등록 없이 건너뜀 |

- 그 밖의 값은 기동 실패. `local`·`test`에서는 `pending` 목록으로도 `service-list` 범위를 쓸 수 있다.
- 표본 전체의 형식·해시 검사는 범위와 무관하게 같다(건너뛰는 계열의 행이 잘못돼도 입력 전체 거부).
- 적재 기록: `declared.scope`·`declared.listVersion`, `details.seriesLoaded`·`seriesSkipped`·`listSeriesNotInSample`(목록의 활성 조합인데 표본에 없는 수)·`daysSkipped`.
- 목록의 활성 조합인데 표본에 없는 계열이 있어도 적재는 진행한다. 그 계열의 지역 코드와 itemId를 WARN 로그와 `details.missingListSeries`에 남긴다.
- 목록의 활성 조합이 가리키는 itemId가 `items`에 없으면 `SERVICE_LIST_UNKNOWN_ITEM_ID`, `items`의 itemId가 중복이면 `SERVICE_LIST_DUPLICATE_ITEM_ID`로 거부한다(저장소 파일은 읽을 때 이미 같은 것을 거부한다).
- `details.days`는 표본 전체의 지역·품목·날짜 수다. 가격 원값은 남기지 않는다.
- 목록의 계열이 표본에 하나도 없으면 `NO_SERVICE_LIST_SERIES`로 거부하고 DB에 손대지 않는다.
- 목록의 계열이 카탈로그에 없거나 비활성이면 기존대로 거부한다. 재실행 무변경·값이 다른 재입력 거부·표본 하나 한 트랜잭션은 범위와 무관하게 같다.
- 계열을 목록과 맞춰 고를 뿐 목록의 `item_id`와 DB의 `price_item.id`는 적재기가 대조하지 않는다(대조는 `service-list` 조회 API가 기동할 때 한다).

## 6. 테스트와 결과

### 6.1 합성 입력

`src/test/resources/price/load/ml-synthetic/`는 ML `ba001c7`을 임시 폴더에 풀어 `tests/test_offline_batch_validation.py`의 `_pipeline`(가짜 전송)을 실행해 만든 표본과 예측 산출물이다. 파일 형식은 ML 코드의 출력이고 값은 지어낸 것이다. 바이트가 manifest 해시와 같도록 `.gitattributes`에서 `-text`로 둔다. 통합 테스트의 인수 도구 대조에는 기존 `SyntheticSnapshot`에 적재기가 요구하는 열(`request_convert_kg_yn`·`request_start`·`request_end`)과 manifest 항목(`snapshot_schema`·`counts`)을 더해 썼다.

### 6.2 결과 (로컬, 2026-12-04)

| 클래스 | 컨테이너 | 건수 | 결과 | 확인한 것 |
|---|---|---|---|---|
| `ActualSnapshotReaderTest` | 없음 | 25 | 통과 | ML 표본 집계, 짝수 중앙값·UNKNOWN 시장, 행·manifest 거부 코드, CSV |
| `ForecastArtifactTest` | 없음 | 25 | 통과 | ML 산출물 읽기, W5 경계, 다른 모양 거부 |
| `PriceLoadGateTest` | 없음 | 17 | 통과 | 배포 설정에서 `prod`·`local`·`test` 모두 적재 빈 없음, `prod`에서 켜면 기동 실패, 필수 선언, 지정한 입력만 적재하는 runner |
| `PriceLoadIntegrationTest` | MySQL·Redis | 11 | 통과 | 아래 |

통합 테스트 11건: 실측 최초 적재와 동일 재실행(전체 행 불변) / I-0~I-3 조회 / 정정 입력 거부(전체 불변, 기록·로그에 가격 없음) / `COLLECTION_FAILED` 갱신 / 카탈로그·단위·비활성·시장명 거부 / 실측 중간 DB 오류 롤백 후 재시도 성공 / 고정 표본 인수 도구의 대표값·API 해시 대조 / 예측 생성·동일 재실행·내용 충돌 / 거부 값 하나로 배치 `FAILED`·이전 정상 배치 유지·새 키 성공 / 결과 INSERT 중 DB 오류로 부분 결과 없음 / 카탈로그·간격 실패와 남은 `RUNNING`·지원하지 않는 산출물.

DB 오류는 테스트가 임시 CHECK 제약을 걸어 일으켰다. `spotless:check`는 통과했다.

### 6.3 실행하지 않은 것

> 2026-12-04 시점의 기록이다. 이 가운데 실행 설정을 준 앱의 end-to-end 적재와 실제 KAMIS 표본의 적재는 2026-12-07 격리 환경에서 실행했다([`SCRUM-94-real-sample-load-evidence.md`](SCRUM-94-real-sample-load-evidence.md)). 예측 산출물, 최소 권한 DB 계정, 동시 실행·성능은 그 실행에도 없다.

- 전체 `mvnw verify`와 기존 통합 테스트(`SyntheticPriceAcceptanceIntegrationTest` 포함). 공유 base 클래스는 메서드 하나의 접근 제한만 `private`→`protected`로 바꿨다. PR CI에서 확인해야 한다.
- 실행 설정을 준 애플리케이션을 직접 기동하는 end-to-end 실행(runner는 mock, 설정 바인딩은 context runner, 적재는 서비스 호출로 각각 확인).
- 실제 ML 산출물, KAMIS 표본, 운영·공유 DB에서의 실행. 최소 권한 DB 계정으로의 실행.
- 동시 실행, 대량 입력, 성능.

### 6.4 운영 실측 적재 경로 (로컬, 2026-12-05, 합성 입력)

| 실행 | 결과 |
|---|---|
| 단위 테스트 10개 클래스(`PriceLoadGateTest` 53, `ActualLoadScopeTest` 4, `ActualSnapshotReaderTest` 25, `ForecastArtifactTest` 25, `PriceReadApiGateTest` 63, `ServiceItemListTest` 26, `ServiceListRegionItemAvailabilityTest` 10, `ItemSourceSelectionTest` 17, `FrozenRetailSampleTest` 6, `PriceDemoServerDataTest` 7) | 236건 통과 |
| 통합 테스트, 한 번에 한 클래스: `PriceLoadIntegrationTest` 12, `PriceProductionLoadIntegrationTest` 2(`prod` 기동 적재 → I-0~I-3), `ServiceCatalogMigrationTest` 5, `PriceServiceListIntegrationTest` 5, `InitialCatalogPriceAcceptanceIntegrationTest` 1 | 25건 통과 |
| `spotless:check` | 통과 |
| `compose.price-load.yaml`을 덧붙인 `docker compose config`(가짜 값) | 값이 빠지면 거부, 채우면 해석 성공, 덧붙이지 않으면 `APP_PRICE_LOAD_*` 없음 |
| `RealSamplePriceAcceptanceIntegrationTest`(`SCRUM-77-recent-retail-sample.md` 3장). 고정 표본 3개 파일의 SHA-256은 `Pins.SCRUM77_20261204`와 같음 | **완료하지 못함.** MySQL 컨테이너 접속 대기 중 호스트 메모리 부족으로 실행이 중단됐고 재시도하지 않았다. 결과 없음 |

**실행하지 않은 것:** 실제 표본을 `prod` 적재 경로에 넣는 실행, 앱 이미지 빌드와 compose 기동, 운영 호스트의 백업·마운트·적재, 전체 `mvnw verify`, GitHub CI.

### 6.5 PR #67 검토 지적 반영 (로컬, 2026-12-05, 합성 입력)

바꾼 것: `dc.sh`의 `config` 검사(앞의 전역 옵션과 `convert` 별칭 포함, 모르는 전역 옵션은 거부), 적재 계층의 app `restart: "no"`, `prod` runner의 예측 입력 거부, 표본에 없는 목록 계열의 WARN·기록, 목록 itemId 오류의 거부 코드, 8.3-2 백업 위치.

| 실행 | 결과 |
|---|---|
| `bash scripts/verify/scrum72-price-load/dc_guard_test.sh`(docker 대역) | 32건 통과 |
| 단위 테스트, 6.4와 같은 10개 클래스(`PriceLoadGateTest` 55, `ActualLoadScopeTest` 7) | 241건 통과 |
| 통합 테스트, 한 번에 한 클래스: `PriceLoadIntegrationTest` 12, `PriceProductionLoadIntegrationTest` 2 | 14건 통과 |
| `spotless:check` | 통과 |
| 가짜 `prod.env`로 `docker compose config` 정적 해석 | 값이 빠지면 거부. 적재 계층을 덧붙이면 app `restart`가 `no`(mysql·redis·caddy는 `unless-stopped`), 덧붙이지 않으면 app `unless-stopped`이고 `APP_PRICE_LOAD_*`·추가 마운트 없음 |
| 8.3-2 백업 블록 | `bash -n` 문법만 확인 |

**실행하지 않은 것:** 적재 실패 뒤 app이 멈춰 있고 되돌리기로 복귀하는지의 실제 compose 기동, 백업 명령 실행, 운영 호스트, `RealSamplePriceAcceptanceIntegrationTest`, 전체 `mvnw verify`, GitHub CI.

## 7. 미정·미구현·남은 위험

| 항목 | 지금 동작 |
|---|---|
| 공통 품목 ID, 운영 제공 목록, 카탈로그 등록 | 적재기는 원천 코드로 조회만. 등록 절차 없음 |
| `calc_rule_version`(#4) | 서비스 이름은 `REGION_MEDIAN_V1`(2026-12-05 사용자 결정), 실행 설정으로 준다(코드 기본값 없음). ML의 실험용 이름 `REGION_MEDIAN_V1_PROVISIONAL`과 다른 값. `COLLECTION_FAILED` 행의 값은 미정 |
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
| 운영 적재 | `prod`는 5.1 조건의 실측 적재만(8·9장). 예측 적재·정정은 불가. 수집·예약은 적재기의 기능이 아니며 운영의 일일 배치가 밖에서 9장 방식을 부른다. 같은 입력의 반복 적재는 막지 않는다(5.1). 운영 DB에는 9장 방식의 실측 적재가 실행됐다(2026-12-07 마스터 확인, [`SCRUM-94-real-sample-load-evidence.md`](SCRUM-94-real-sample-load-evidence.md) 10장). 8장 방식의 실행 기록은 없다 |

## 8. 운영(`prod`) 실측 적재 절차 — app 재생성 방식(권장하지 않음)

> **서비스 `app`을 다시 만드는 이 방식은 적재하는 동안 API가 내려간다.** 서비스를 끄지 않는 9장의 일회성 컨테이너 방식을 권장한다. 이 장은 `compose.price-load.yaml`을 쓰는 방식의 기록이며 파일은 지우지 않았다.

**아직 어떤 서버에서도 실행하지 않았다.** 아래 명령은 `docker compose config`의 정적 해석만 확인했고(가짜 값), 운영 호스트의 백업·마운트 권한·적재는 미검증이다. 운영 호스트의 `deploy/`에서 담당자가 실행한다.

### 8.1 시작 전에 알아야 할 것

- 적재는 **서비스 중인 app 컨테이너가 기동하면서** 한다(그래서 성공해도 프로세스가 계속 떠 있고 끝났는지는 기록 파일로만 안다). 실패하면 기동이 실패하고, 이 계층은 app의 `restart`를 `"no"`로 두므로 **app이 멈춘 채로 있다.** 다시 시도하지 않으며 설정을 되돌릴 때(8.3-5)까지 **API 전체가 내려가 있다.** 같은 이미지·표본·규칙 버전으로 격리 환경에서 먼저 확인하고 점검 시간에 한다.
- 서비스 `calc_rule_version`은 `REGION_MEDIAN_V1`이다(2026-12-05 사용자 결정). 코드 기본값이 아니라 실행 설정(`PRICE_LOAD_CALC_RULE_VERSION`)으로 준다. 여기서 넣은 값이 행에 남고, 같은 날짜를 다른 값으로 다시 적재하면 `UNAPPROVED_ACTUAL_CHANGE`로 거부된다. 승인된 정정 경로가 없어 되돌리는 방법은 DB 복원뿐이다.
- `collectedAt`은 저장하지 않는다(조회 응답 `null`). KAMIS 이용·재배포·출처 표시 조건은 확인되지 않았다.
- 적재는 조회 API를 켜지 않는다. 노출은 별도 결정이며 설정은 `docs/price/price-read-api.md` 0장이다.
- 이 경로가 든 커밋의 이미지가 먼저 배포돼 있어야 하고(카탈로그 초기 데이터 `V202612051000` 적용 포함, `docs/db/price.md` §3.3). `prod.env`에는 `APP_PRICE_LOAD_`로 시작하는 키를 두지 않는다. 특히 `APP_PRICE_LOAD_PREDICTIONS_*`가 있으면 기동이 거부된다.

### 8.2 환경 변수

`compose.price-load.yaml`이 app 컨테이너에 넣는 값(`prod`·DB·Redis·JWT 등 평소 값은 `prod.env` 그대로):

| 환경 변수 | 값의 출처 |
|---|---|
| `APP_PRICE_LOAD_ENABLED` | 파일에 고정(`true`) |
| `APP_PRICE_LOAD_DATAORIGIN` | 파일에 고정(`kamis`). 선언일 뿐 검증이 아니다 |
| `APP_PRICE_LOAD_REPORTDIR` | 파일에 고정(컨테이너 안 경로) |
| `APP_PRICE_LOAD_ACTUALS_SNAPSHOTDIR` | 파일에 고정(컨테이너 안 경로) |
| `APP_PRICE_LOAD_ACTUALS_SCOPE` | 파일에 고정(`service-list`) |
| `APP_PRICE_LOAD_ACTUALS_CALCRULEVERSION` | 셸의 `PRICE_LOAD_CALC_RULE_VERSION` |
| `APP_PRICE_LOAD_PRODUCTIONAPPROVAL` | 셸의 `PRICE_LOAD_PRODUCTION_APPROVAL` |

셸에서 함께 줘야 하는 호스트 경로: `PRICE_LOAD_SNAPSHOT_HOST_DIR`, `PRICE_LOAD_REPORT_HOST_DIR`.

### 8.3 순서

1. **표본과 폴더.** ML `kamis-freeze-market` 출력 폴더(`manifest.json`, `market_rows.csv`)를 호스트의 저장소 밖에 복사하고 `sha256sum`으로 넘겨받은 해시와 대조한다. 앱 컨테이너 사용자는 uid·gid `10001`이다.

   ```bash
   sudo install -d -m 755 /srv/agrihungry-price-load/snapshot
   sudo install -d -m 750 -o 10001 -g 10001 /srv/agrihungry-price-load/reports
   sudo install -m 644 <받은 폴더>/manifest.json <받은 폴더>/market_rows.csv /srv/agrihungry-price-load/snapshot/
   sha256sum /srv/agrihungry-price-load/snapshot/*
   ```

2. **전환 전 DB 백업.** SCRUM-52 가이드 6절의 백업 계정으로 덤프해 저장소 checkout 밖의 백업 폴더 `~/agrihungry-backups`(권한 700)에 둔다. 명령 형식은 `docs/deployment/SCRUM-38-r2-profile-image-rollout.md` 4-2와 같다(백업 계정이 없으면 그 절에서 만든다). 이 절의 명령과 복원은 이 적재 절차로는 실행한 적이 없다. 복원 절차(SCRUM-52 가이드 6절)를 확인하지 못했으면 되돌릴 수 있다고 보지 않는다.

   ```bash
   cd ~/agrihungry-be/deploy
   set -o pipefail
   install -d -m 700 ~/agrihungry-backups
   dump=~/agrihungry-backups/before-price-load-$(date -u +%Y%m%dT%H%M%SZ).sql.gz
   ( umask 077; bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysqldump -ubackup --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' </dev/null | gzip > "$dump" ) \
     && gzip -t "$dump" && gunzip -c "$dump" | tail -n 1 | grep '^-- Dump completed' && sha256sum "$dump"
   ```

   마지막 두 줄(`-- Dump completed …`, 해시)이 나오지 않으면 백업이 없는 것이므로 적재하지 않는다. 덤프에는 개인정보가 있다.

3. **적재.** 값은 이 셸에만 둔다.

   ```bash
   export PRICE_LOAD_SNAPSHOT_HOST_DIR=/srv/agrihungry-price-load/snapshot
   export PRICE_LOAD_REPORT_HOST_DIR=/srv/agrihungry-price-load/reports
   export PRICE_LOAD_CALC_RULE_VERSION=REGION_MEDIAN_V1
   export PRICE_LOAD_PRODUCTION_APPROVAL=<승인 날짜나 식별자>
   bash dc.sh -f compose.price-load.yaml config --quiet    # --quiet 없이 쓰지 않는다(비밀 출력)
   bash dc.sh -f compose.price-load.yaml up -d app
   ```

4. **확인.** `bash dc.sh logs --tail 100 app`에서 `price load … SUCCEEDED`와 건수를 보고, `curl -fsS http://127.0.0.1:8080/actuator/health`가 `UP`인지 본다. 기록 폴더의 `*.result.json`에서 `outcome`, `seriesLoaded`·`seriesSkipped`·`listSeriesNotInSample`, `inserted`·`unchanged`, 입력 해시를 확인한다(`sudo cat`).

5. **설정 되돌리기(성공·실패 모두, 바로).** 추가 파일 없이 app을 다시 만들면 적재 설정과 마운트가 사라진다.

   ```bash
   bash dc.sh up -d app
   unset PRICE_LOAD_SNAPSHOT_HOST_DIR PRICE_LOAD_REPORT_HOST_DIR PRICE_LOAD_CALC_RULE_VERSION PRICE_LOAD_PRODUCTION_APPROVAL
   bash dc.sh exec -T app sh -c 'env | grep -c "^APP_PRICE_LOAD_"'    # 0 이어야 한다(grep은 0건이면 종료 코드 1)
   curl -fsS http://127.0.0.1:8080/actuator/health
   ```

   되돌리기 전의 app은 `restart: "no"`라 비정상 종료나 호스트·Docker 재시작 뒤에 스스로 올라오지 않는다. 되돌리면 `compose.prod.yaml`의 `unless-stopped`로 돌아간다. 되돌리지 않은 컨테이너를 손으로 다시 시작하면(`bash dc.sh restart app` 등) 적재를 다시 시도한다. 같은 입력이면 행은 바뀌지 않지만, 표본·기록 폴더가 없어지거나 못 쓰게 되면 기동이 실패한다. 표본 폴더는 이용 조건에 맞게 보관하거나 지우고, 기록 폴더와 백업은 남긴다.

### 8.4 실패하면 남는 것

| 상황 | DB | 파일·앱 | 할 일 |
|---|---|---|---|
| 설정 조건 위반(5.1) | 손대지 않음 | 기록 없음. 로그에 어긴 조건. 앱 기동 실패(app이 멈춘 채로 있고 API 중단) | 8.3-5로 되돌린 뒤 값을 고친다 |
| 마운트 경로 없음 | 손대지 않음 | compose가 컨테이너를 만들지 못함. 이때 이전 app이 남아 있는지 `bash dc.sh ps`로 본다 | 경로를 고치거나 8.3-5 |
| 기록 폴더에 못 씀 | 손대지 않음 | `REPORT_UNWRITABLE`, 앱 기동 실패(app이 멈춘 채로 있고 API 중단) | 되돌린 뒤 권한 수정 |
| 입력·계약 거부, DB 오류 | 실측·시장·연결 **전부 롤백**(Flyway가 적용한 카탈로그는 그대로) | `result.json`의 `REJECTED`·`FAILED`와 오류 코드·위치. 앱 기동 실패(app이 멈춘 채로 있고 API 중단) | 되돌린 뒤 원인 확인. 같은 입력 재시도 가능 |
| 프로세스 중단(메모리 부족 등) | 커밋 전이면 롤백, 커밋 뒤면 전부 반영 | `started.json`만 남을 수 있음. app은 다시 시작하지 않음(API 중단) | 되돌린 뒤 `price_daily_actual` 건수를 직접 확인. 같은 입력 재실행은 무변경 |
| 성공했지만 잘못된 자료를 넣음 | 반영됨 | | 정정·삭제 경로 없음. 8.3-2의 백업으로 복원(복원 이후의 다른 쓰기도 함께 사라진다) |

## 9. 적재만 하고 종료하는 실행 (`exit-after-load`, SCRUM-80, 권장)

서비스 `app`은 그대로 두고, **같은 이미지·같은 `prod.env`·같은 게이트·같은 적재 서비스·같은 기록**(`started.json`/`result.json`)으로 한 번 적재한 뒤 스스로 끝나는 별도 컨테이너를 띄운다. 적재가 끝나면 종료 코드로 성공·실패를 알 수 있다. 9.6은 2026-12-06의 기록이다. 이후 2026-12-07에 실제 KAMIS 표본으로 격리 환경에서 실행했고(성공 종료 코드 0·재실행 무변경), 운영에서도 이 방식으로 적재하고 있다(마스터 확인). 둘 다 [`SCRUM-94-real-sample-load-evidence.md`](SCRUM-94-real-sample-load-evidence.md)에 있다.

### 9.1 켜는 법과 동작

- 설정 `app.price.load.exit-after-load`(환경 변수 `APP_PRICE_LOAD_EXITAFTERLOAD`). 기본 `false`이며 꺼져 있으면 지금까지의 동작과 같다. `true`는 `app.price.load.enabled=true`와 함께만 허용한다(아니면 기동 실패. 적재 없이 성공으로 끝나는 것을 막는다). 게이트 조건(5.1)은 그대로이며 이 값은 조건을 바꾸지 않는다.
- 켜면 `actuals`·`predictions`가 둘 다 없을 때 아무것도 안 하고 성공하지 않고 `NOTHING_TO_LOAD`로 거부한다.
- **서비스 인스턴스 노릇을 하지 않는다.**

  | 서비스용 일 | 막는 방법 |
  |---|---|
  | HTTP 포트 | `PriceLoadRunOnceEnvironment`(`spring.factories`)가 `server.port`·`management.server.port`를 `-1`로 둔다(설정 파일·환경 변수보다 앞). Boot는 수신 포트를 열어 두지 않는다(Tomcat Connector 객체의 수명 주기 상태는 `STARTED`로 보일 수 있으나 `getPort()`가 -1이며 소켓은 바인딩되지 않는다). 웹 컨텍스트와 빈은 서비스와 같게 만들어진다(웹 없는 컨텍스트로 띄우면 보안·MVC 설정이 같은 방식으로 뜨는지 확인할 수 없어 택하지 않았다) |
  | `@Scheduled` 정리 작업(세션·프로필 이미지·게시글 이미지·알림 보관) | `@EnableScheduling`을 `PostImageConfig`에서 `SchedulingConfig`로 옮기고 `@ConditionalOnServiceInstance`를 붙였다. 서비스에서는 이전과 같고, 이 모드에서는 스케줄 후처리기가 없어 어떤 `@Scheduled`도 실행되지 않는다(스케줄러 빈은 만들어지지만 호출되지 않는다) |
  | SSE 알림 스트림 | `NotificationStreams`와 `NotificationStreamController`에 `@ConditionalOnServiceInstance`. 두 빈이 없다 |
  | DB 마이그레이션(Flyway) | **검증만**(`Flyway.validate()`). 끄는 대신 검증을 택한 이유: 서비스 `app`이 스키마를 관리하므로 이 프로세스가 바꾸면 안 되고, 검증하면 서비스 `app`보다 이미지가 앞서거나 뒤처져 적용되지 않은 마이그레이션이 있거나 이력의 체크섬이 다를 때 DB에 쓰기 전에 기동이 실패한다. (JPA `ddl-auto=validate`는 SCRUM-93에서 없어졌다) |

- **남는 것**: 비밀번호 재설정 메일 실행기(`PasswordResetDispatcher`)의 유휴 스레드 풀, Redis 연결(**지연 생성이라 Redis 장애는 기동 실패(1)로 드러나지 않을 수 있다**. 적재 경로가 Redis를 쓰지 않으면 Redis가 죽어 있어도 0으로 끝날 수 있다), Hikari 풀 등 평소 앱과 같은 인프라 빈은 만들어진다. 요청이나 도메인 이벤트가 없어 일을 하지 않는다. 알림 발행은 도메인 서비스 호출이 있어야 일어나며 적재 경로에는 없다. 새로 추가되는 `@Scheduled`는 `@EnableScheduling`이 없어 자동으로 막히지만 `@Scheduled`가 아닌 새 백그라운드 일(`SmartLifecycle`·자체 스레드)은 `@ConditionalOnServiceInstance`를 직접 붙여야 한다.

### 9.2 종료 코드

| 종료 코드 | 뜻 | `result.json` | 비고 |
|---|---|---|---|
| `0` | 성공 | `outcome=SUCCEEDED` | 같은 입력 재실행도 0(`unchanged`만 늘고 행은 바뀌지 않음) |
| `1` | 기동 실패·게이트 거부 | 없음 | 5.1 조건 위반, `exit-after-load=true`인데 `enabled`가 아님, 설정 오류, DB 접속 실패(Redis는 지연 생성이라 해당 안 될 수 있다, 9.1), Flyway 검증 실패(적용되지 않은 마이그레이션·체크섬 불일치), 스키마 검증 실패. DB에 쓰지 않았다 |
| `2` | 입력 거부 | `outcome=REJECTED`, `errorCode` | 빈 표본(`EMPTY_SNAPSHOT`), 값이 다른 재입력(`UNAPPROVED_ACTUAL_CHANGE`), 형식·체크섬 오류 등. 입력 전체가 롤백됐다. runner 단계 거부(`SNAPSHOT_DIR_NOT_SET`·`NOTHING_TO_LOAD`·`PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION`)는 `started.json` 없이 2다 |
| `3` | 실행 실패 | `outcome=FAILED`, `errorCode=DB_ERROR`·`UNEXPECTED_ERROR` | DB 오류, 예상 못 한 오류. 커밋 여부가 불확실하면 `started.json`만 남을 수 있다 |

`REPORT_UNWRITABLE`(기록 폴더에 못 씀)은 종료 코드 2이며 DB에 손대지 않았고 `result.json`도 없다. 컨테이너가 OOM으로 죽으면 Docker의 종료 코드(137 등)가 나오며 `started.json`만 남을 수 있다 — 0이 아니면 모두 실패로 본다.

**힙 부족과 호출자 판정:** 이미지 `JAVA_OPTS`에 `-XX:+ExitOnOutOfMemoryError`가 있다(`Dockerfile`). 힙이 모자라면 JVM이 `OutOfMemoryError`로 종료해 종료 코드가 3일 수 있고, 이때는 `result.json` 없이 `started.json`만 남는다(컨테이너 메모리 한도 초과는 OOM killer로 137). 그래서 호출자는 종료 코드만 보지 않고 **`result.json`의 존재와 `outcome`을 함께 확인**해야 한다(코드 0이어도 `outcome=SUCCEEDED`인 `result.json`이 이번 실행의 것인지 확인).

### 9.3 환경 변수

`compose.price-load-once.yaml`의 서비스 `price-load`가 컨테이너에 넣는 값(`prod`·DB·Redis·JWT 등 평소 값은 `prod.env` 그대로). 8.2와 같고 `APP_PRICE_LOAD_EXITAFTERLOAD`(파일에 고정, `true`)만 더해진다. `PRICE_LOAD_CALC_RULE_VERSION`·`PRICE_LOAD_PRODUCTION_APPROVAL`·`PRICE_LOAD_SNAPSHOT_HOST_DIR`·`PRICE_LOAD_REPORT_HOST_DIR`은 셸에서 export 하며 하나라도 비면 compose가 거부한다. `prod.env`에는 `APP_PRICE_LOAD_`로 시작하는 키를 두지 않는다. 표본 폴더는 읽기 전용, 기록 폴더는 uid 10001이 쓸 수 있어야 한다(8.3-1과 같다).

컨테이너 설정: `restart: "no"`, 포트 공개 없음, default 네트워크(MySQL·Redis), `mem_limit` 기본 `640m`(`PRICE_LOAD_MEM_LIMIT`로 바꾸되 서버 여유(2026-12-06 실측 약 2.1GB, `app` 768MiB 한도·사용 약 415MiB. app 한도는 2026-12-21에 1GiB로 올렸다. [SCRUM-160](SCRUM-160-load-test.md))를 고려해 1g를 넘기지 않는다). 힙은 한도의 75%(이미지 기본 `JAVA_OPTS`)다. `prod.env`에 `JAVA_OPTS`를 지정하면 `env_file`로 이 컨테이너에도 전달된다([`deploy/prod.env.example`](../../deploy/prod.env.example)). `profiles`가 있어 `up`·`up -d`에 딸려 뜨지 않고 `run`으로만 뜬다.

### 9.4 순서

8.3의 1(표본과 폴더)·2(전환 전 DB 백업)는 같다. 서비스를 내리지 않으므로 점검 시간이 필요 없지만 백업은 같은 이유로 둔다.

```bash
cd ~/agrihungry-be/deploy
export PRICE_LOAD_SNAPSHOT_HOST_DIR=/srv/agrihungry-price-load/snapshot
export PRICE_LOAD_REPORT_HOST_DIR=/srv/agrihungry-price-load/reports
export PRICE_LOAD_CALC_RULE_VERSION=REGION_MEDIAN_V1
export PRICE_LOAD_PRODUCTION_APPROVAL=<승인 날짜나 식별자>
bash dc.sh -f compose.price-load-once.yaml config --quiet    # --quiet 없이 쓰지 않는다(비밀 출력)
bash dc.sh -f compose.price-load-once.yaml run --rm --no-deps price-load; echo "exit=$?"
unset PRICE_LOAD_SNAPSHOT_HOST_DIR PRICE_LOAD_REPORT_HOST_DIR PRICE_LOAD_CALC_RULE_VERSION PRICE_LOAD_PRODUCTION_APPROVAL
```

- `run --rm`은 컨테이너의 종료 코드를 그대로 돌려주고 컨테이너를 지운다. `up`을 쓰지 않는다. `app`은 다시 만들어지지 않으므로 되돌릴 설정이 없다.
- `--no-deps`를 반드시 붙인다. `price-load`에는 `depends_on`을 두지 않았다(`run`은 의존 서비스를 설정이 바뀐 경우 다시 만들어 서비스 중인 MySQL·Redis를 재시작할 수 있어서). 대신 MySQL·Redis가 떠 있지 않으면 DB 접속 실패로 종료 코드 1(적재 없음)이 된다.
- **동시 실행을 막는 장치가 없다.** 이미 실행 중인 `price-load`나 같은 기록 폴더를 쓰는 다른 적재가 있는지 호출자가 확인하고 겹쳐 실행하지 않는다.
- 이 절차는 `app`이 이미 이 커밋의 이미지로 떠서 스키마를 마이그레이션한 뒤에 한다(Flyway 검증, 9.1).
- 결과는 종료 코드와 기록 폴더의 `*.result.json`으로 판정한다(9.5).

### 9.5 실패했을 때 볼 것

1. 종료 코드(9.2 표).
2. 기록 폴더의 가장 최근 `*.result.json`의 `outcome`·`errorCode`·`errorLocation`·`details`(`manifestSha256`, `marketRows`, `inserted`·`unchanged`, `seriesLoaded` 등). 가격 원값은 없다. `result.json` 없이 `started.json`만 있으면 결과를 DB(`price_daily_actual` 건수)로 확인해야 하는 시도다. 종료 코드 1이면 기록이 없고 컨테이너 로그(`docker compose logs`가 아니라 `run`의 출력, 또는 `docker logs`)에 어긴 조건이 있다.
3. 같은 입력의 재실행은 안전하다(무변경). 값이 다른 입력(`UNAPPROVED_ACTUAL_CHANGE`)은 정정 경로가 없어 적재할 수 없다(7장).

**범위 밖(이 문서·이 PR이 하지 않는 것)**: 예약 실행(매일 수집 → 적재 → 판정을 도는 스크립트와 예약 등록)과 실패 알림, 실행 기록 테이블, 정정 경로, 예측 적재, 수집은 이 PR의 범위가 아니다. 이 문서는 예약 스크립트가 부를 "적재" 단계의 실행 방식과 종료 코드까지만 정한다.

### 9.6 테스트와 결과 (로컬, 2026-12-06, 합성 입력)

| 대상 | 의존 | 건수 | 결과 |
|---|---|---|---|
| `PriceLoadRunOnceTest` | 없음(저장소는 대역) | 14 | 통과. 게이트 규칙, 빈 구성, 서비스용 빈 부재, 종료 코드 매핑(Boot가 runner 실패를 2·3으로 바꿈), 성공 `SUCCEEDED`, 입력 거부 `REJECTED`, DB 오류 `FAILED`와 원값 미기록, `NOTHING_TO_LOAD` |
| `PriceLoadRunOnceWebTest` | 없음 | 1 | 통과. 켜면 서블릿 컨텍스트가 포트를 열지 않음(끄면 열림, 대조) |
| 종료 코드 실측(저장소 밖 임시 프로브, 비웹 컨텍스트) | 없음 | 3 | 성공 0, 거부 2, 실패 3. 다른 스레드가 살아 있어도 `System.exit`로 끝남 |
| `PriceLoadGateTest` 55, `ActualLoadScopeTest` 7 | 없음 | 62 | 기존 단언 그대로 통과 |
| `dc_guard_test.sh` | 없음 | 36 | 통과(새 파일의 `config`는 거부, `run --rm`은 통과) |
| `compose.price-load-once.yaml`을 덧붙인 `docker compose config`(가짜 값) | 없음 | | 값이 빠지면 거부, 채우면 해석 성공, 덧붙이지 않으면 서비스 없음, 포트 없음, `app` 불변 |
| `PriceLoadRunOnceIntegrationTest`(전체 앱 + MySQL·Redis: 성공 0·재실행 무변경·값 변경 2·표본 거부 2·게이트 거부, 포트·스케줄·SSE 부재, Flyway 이력 불변) | Docker | 4 | **로컬에서 실행하지 못함**(Docker 데몬 없음, 4건 건너뜀). PR CI에서 확인해야 한다 |

**실행하지 않은 것:** 위 통합 테스트와 기존 통합 테스트 전체(이 호스트는 Docker 데몬이 없고 메모리가 빠듯해 전체 `mvnw verify`를 돌리지 않았다. PR CI의 몫), 이미지 빌드와 컨테이너 기동, 운영 호스트에서의 실행, 실제 `docker compose run`의 종료 코드 전달.

## 10. 예측 v2 머리 `forecast-batch.json` (SCRUM-71, 팀 계약 초안, local·test 전용)

- 2026-12-07 추가. 팀 계약 **초안**을 따른 **로컬 구현**이며 운영 예측 적재를 켜지 않는다. 공개 I-4, 정책 임계값, 52주 수용 기준은 바꾸지 않았다. 서비스 승인을 뜻하지 않는다.
- v1(2.2·3.2·5장의 `artifact` + 실행 설정)은 그대로다. 기존 호출자·형식·설정 키는 바뀌지 않았다.

### 10.1 형식

머리 `forecast-batch.json`과 몸통 `forecast_artifact.json`이 **같은 폴더**에 있다. 머리는 정확히 아래 10개 키의 JSON 객체다(빠지거나 더 있으면 거부, 같은 키 두 번도 거부). `artifact_schema`만 정수, 나머지는 모두 문자열.

| 키 | 규칙 |
|---|---|
| `artifact_schema` | 정수 `2`(`"2"`·`2.0` 거부) |
| `artifact_id` | `agrihungry-forecast-batch-v2` |
| `batch_key`·`model_version` | 1~64자, `[A-Za-z0-9][A-Za-z0-9._-]*`(ASCII). 다듬지 않는다(앞뒤 공백이 있으면 거부) |
| `evaluation_id` | 1~128자, 같은 문자 규칙. 평가 근거 참조. 기본값 없음. DB에 저장하지 않고 적재 기록(`details.evaluationId`)에 남긴다 |
| `generated_at` | KST 벽시계 `YYYY-MM-DDTHH:mm:ss` + 선택적 소수 초 1~6자리, 연도 1000~9999, offset 없음(`Z`·`+09:00` 거부) |
| `base_date` | `YYYY-MM-DD`, 몸통의 `base_date`와 같아야 한다(`BASE_DATE_MISMATCH`) |
| `prediction_interval` | `D1_D7_D14_D28`. 모든 점이 같이 쓰는 라벨(horizon 1·7·14·28 모두 이 값) |
| `forecast_file` | 정확히 `forecast_artifact.json`(경로 구분자·`..` 불가). 머리와 같은 폴더의 그 파일만 읽고, 링크(symlink)는 받지 않는다 |
| `forecast_sha256` | 몸통 UTF-8 바이트의 SHA-256, 소문자 16진수 64자(대문자·접두어 거부) |

몸통은 v1 산출물 그대로다(`scrum70-offline-forecast-v1`, schema 1, `OFFLINE_PROVISIONAL_NOT_FOR_SERVICE`, 검증된 horizon 1·7·14·28, 가격·단위 의미와 W5 변환 동일). 2.2의 v1 검사를 모두 거친다.

### 10.2 처리 순서와 보장

1. 적재 기록 `started.json`(`declared.artifactId`).
2. 머리 검사(모양 → 식별자 → 시각·날짜 → 해시 형식).
3. 몸통을 **한 번** 읽어 그 바이트로 해시를 대조(`FORECAST_DIGEST_MISMATCH`)하고, **같은 바이트**를 해석한다. 확인한 내용과 적재하는 내용이 다를 수 없다.
4. 몸통 `base_date` 대조.
5. 여기까지 하나라도 틀리면 `REJECTED`이며 **DB를 읽지도 쓰지도 않는다**(예측 배치 행 없음).
6. 이후는 v1과 같은 `PredictionLoadService` 경로: 첫 적재 `CREATED`, 같은 키·같은 내용은 `UNCHANGED`, 같은 키·다른 내용(생성 시각 포함)은 `BATCH_KEY_CONTENT_CONFLICT`, `RUNNING`·`FAILED` 키는 `BATCH_KEY_NOT_RETRYABLE`, 점 하나의 거부는 배치 전체 `FAILED`.

적재 기록 `details`: `manifestSha256`, `batchKey`, `modelVersion`, `generatedAt`, `predictionInterval`, `evaluationId`, `artifactSha256`, `baseDate`, `outcome`, `results`, `batchId`·`batchStatus`. 가격 원값은 남기지 않는다.

거부 코드(머리): `MANIFEST_MISSING`, `MANIFEST_INVALID`(UTF-8·JSON·중복 키·객체 뒤의 추가 값), `UNSUPPORTED_MANIFEST`(키 집합·타입·schema·ID·라벨·파일 이름, 머리 파일 이름이 `forecast-batch.json`이 아님), `INVALID_BATCH_KEY`, `INVALID_MODEL_VERSION`, `INVALID_EVALUATION_ID`, `INVALID_GENERATED_AT`, `INVALID_DATE`, `INVALID_FORECAST_SHA256`, `ARTIFACT_MISSING`, `FORECAST_DIGEST_MISMATCH`, `BASE_DATE_MISMATCH`. 몸통의 거부 코드는 v1과 같다.

### 10.3 설정 예시 (local·test)

아래 값은 형식을 보이는 합성 예시다.

```yaml
app:
  price:
    load:
      enabled: true
      data-origin: synthetic
      report-dir: ./build/price-load-reports
      predictions:
        # v2: 이 키 하나만 준다. 배치 키·모델 버전·생성 시각·간격 라벨은 머리에서 읽는다.
        manifest: ./path/to/batch-0001/forecast-batch.json   # 같은 폴더에 forecast_artifact.json
```

- `predictions.manifest`와 v1 키(`artifact`·`batch-key`·`model-version`·`generated-at`·`intervals`)를 **함께 주면** 값이 비어 있어도 실측을 포함해 아무것도 적재하지 않고 `PREDICTION_INPUT_MIXED`로 실패한다. `manifest`가 비어 있으면 `MANIFEST_NOT_SET`(실측도 적재하지 않음).
- 환경 변수: `APP_PRICE_LOAD_PREDICTIONS_MANIFEST`.
- `prod`: SCRUM-122부터 `manifest` 하나를 받되 몸통이 운영 참고용이어야 한다. 이 절의 실험용 몸통은 `OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION`으로 거부한다(5.1).
- 조회(I-4)에서 이 배치를 보려면 조회 설정 `prediction-interval`이 `D1_D7_D14_D28`이어야 한다(조회 쪽 설정·정책은 바꾸지 않았다).

### 10.4 테스트

| 클래스 | 의존 | 확인한 것 |
|---|---|---|
| `ForecastBatchManifestTest` | 없음 | 머리 읽기·라벨 매핑, 시각·ID 경계, 모양·키 집합·타입·경로·해시·시각·날짜 거부, 몸통 변조, v1 몸통 검사 유지, 파일 이름·UTF-8 |
| `PredictionLoadManifestTest` | 없음(저장소 대역) | 해시 불일치 등 머리 거부 시 저장소 호출 0회·`REJECTED` 기록, 받는 머리의 결과 행 = 같은 몸통을 v1 설정(모든 horizon 같은 라벨)으로 적재한 행 |
| `PriceLoadGateTest`(추가분) | 없음 | `manifest` 바인딩, runner의 v2 분기, 섞인 설정·빈 머리 거부(실측 미적재), `prod`의 설정 키·환경 변수·runner 거부 |
| `PriceLoadIntegrationTest#manifestBatchFollowsTheSameRules` | MySQL·Redis(Docker) | 해시 불일치 시 배치·결과 0행, 생성 4건(`D1_D7_D14_D28`), 무변경 재실행, 생성 시각이 다른 머리의 충돌, `FAILED` 키 재사용 거부 |
