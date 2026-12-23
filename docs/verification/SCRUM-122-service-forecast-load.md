# SCRUM-122 BE: 운영 참고용 예측의 적재와 I-4 켜기

> 후속 결과 (2026-12-23 기준): 아래 1장의 설정과 일회성 적재로 운영에서 I-4 예측이 켜졌고, 일일 배치(매일 10:00 KST)가 가격 전용 모델 `lgbm-price-v1`의 예측을 적재해 제공한다(기준일 +1·7·14·28일, 10·90 분위수, 166조합 기준 최대 664점. SCRUM-127의 개선안은 채택하지 않아 모델은 그대로다). 12월 16일 운영 확인에서 166개 조합의 예측 API 응답이 모두 200이었고 12월 22일 공개 API에서도 확인했다([README 8.3](../../README.md#83-운영-연동), [가격 조회 API](../price/price-read-api.md), [ML 산출물 계약](https://github.com/AgriHungry/agrihungry-ml/blob/702912b/docs/service-forecast-contract.md)). 아래 "이 변경만으로 운영 동작은 켜지지 않는다"와 6.2의 운영 미확인은 2026-12-11 작성 시점의 기록이다. 1~5장의 명령·환경 변수는 현재 `deploy/compose.price-forecast-load-once.yaml`과 같다.

- 작성일: 2026-12-11
- 범위: ML `agrihungry-service-forecast-v1`(`SERVICE_REFERENCE`) 산출물의 적재, `prod` 적재·조회 게이트, I-4의 구간 응답. 새 마이그레이션 없음, 응답 모양 변경 없음.
- **이 변경만으로 운영 동작은 켜지지 않는다.** 아래 설정을 넣기 전까지 운영 I-4는 503이고 예측은 적재되지 않는다. 이 작업에서 운영 서버·운영 DB·운영 설정은 건드리지 않았다.
- 결정(2026-12-09·12-11): 예측을 정확도를 보증하지 않는 "참고용"으로 10~90% 범위와 함께 낸다.
- 따른 계약: ML 저장소 `origin/dev` `a3cba7a`의 `docs/service-forecast-contract.md`(SCRUM-116), `models/service_forecast.py`. 읽기만 했다.

## 1. 운영에서 켜는 설정

### 1.1 조회(I-4)

`prod.env`에 한 줄을 더하고 `app`을 다시 만든다. 조회 API는 이미 켜진 구성(`docs/price/price-read-api.md` 0장의 운영 조건)이어야 한다.

| 변수 | 값 |
| --- | --- |
| `APP_PRICE_READAPI_PREDICTIONINTERVAL` | `D1_D7_D14_D28` (`prod`는 이 값만. 다른 값은 기동 실패. 기본값 없음) |

```bash
bash dc.sh up -d app
```

**같은 설정이 출하 관찰(SCRUM-118, WG API)의 예측도 켠다.** 그 응답의 `prediction.status`가 `DISABLED`에서 실제 상태로 바뀐다(`docs/watch/shipment-watch-contract.md` 7장).

### 1.2 예측 적재 (일회성 컨테이너, 예측만)

`deploy/compose.price-forecast-load-once.yaml`. 이미지(`APP_IMAGE`)는 이 변경이 든 것이어야 하고 서비스 `app`은 다시 만들지 않는다. 셸에서 export 하며 `prod.env`에 두지 않는다.

| 셸 변수 | 값 |
| --- | --- |
| `PRICE_FORECAST_HOST_DIR` | ML 산출물 폴더(`forecast-batch.json` + `forecast_artifact.json`)의 호스트 절대 경로. uid 10001이 읽을 수 있어야 한다 |
| `PRICE_LOAD_REPORT_HOST_DIR` | 적재 기록 폴더(uid 10001 쓰기) |
| `PRICE_LOAD_PRODUCTION_APPROVAL` | 적재를 승인한 날짜나 식별자 |

```bash
cd ~/agrihungry-be/deploy
export PRICE_FORECAST_HOST_DIR=<산출물 폴더> PRICE_LOAD_REPORT_HOST_DIR=<기록 폴더> PRICE_LOAD_PRODUCTION_APPROVAL=<승인 값>
bash dc.sh -f compose.price-forecast-load-once.yaml config --quiet
bash dc.sh -f compose.price-forecast-load-once.yaml run --rm --no-deps forecast-load; echo "exit=$?"
```

파일이 컨테이너에 넣는 값(참고):

| 환경 변수 | 값 |
| --- | --- |
| `APP_PRICE_LOAD_ENABLED` / `APP_PRICE_LOAD_EXITAFTERLOAD` | `true` / `true` |
| `APP_PRICE_LOAD_DATAORIGIN` | `kamis` |
| `APP_PRICE_LOAD_ACTUALS_SCOPE` | `service-list` (`prod` 게이트의 기존 조건) |
| `APP_PRICE_LOAD_PRODUCTIONAPPROVAL` | `PRICE_LOAD_PRODUCTION_APPROVAL` |
| `APP_PRICE_LOAD_REPORTDIR` | 컨테이너 안 기록 경로 |
| `APP_PRICE_LOAD_PREDICTIONS_MANIFEST` | `/var/agrihungry/price-load/forecast/forecast-batch.json` |

표본 폴더(`…_ACTUALS_SNAPSHOTDIR`)와 산출 규칙 버전(`…_ACTUALS_CALCRULEVERSION`)이 **둘 다 없고** 머리가 있으면 예측만 적재한다. 하나라도 주면 실측 설정으로 보고 기존 검사를 받는다.

### 1.3 일일 배치에서의 순서

1. 실측 적재: 지금의 `compose.price-load-once.yaml` 호출 그대로(파일·변수 변경 없음).
2. ML `service-forecast` 실행(입력 CSV 내보내기와 이 실행은 이 저장소의 범위 밖).
3. 예측 적재: 1.2의 호출.

실측과 예측을 **한 번에** 적재하려면 기존 파일의 `run`에 두 가지만 더한다.

```bash
bash dc.sh -f compose.price-load-once.yaml run --rm --no-deps \
  -e APP_PRICE_LOAD_PREDICTIONS_MANIFEST=/var/agrihungry/price-load/forecast/forecast-batch.json \
  -v "<산출물 폴더>:/var/agrihungry/price-load/forecast:ro" \
  price-load; echo "exit=$?"
```

- 순서는 실측 → 예측이며 **한 트랜잭션이 아니다.** 예측이 거부돼도 실측은 적재된 채 종료 코드가 0이 아니다. 기록(`result.json`)은 실측·예측 각각 하나씩 남는다.
- `-v`는 호스트 경로가 없으면 빈 폴더를 만들 수 있다. 그러면 `MANIFEST_MISSING`이다.
- `APP_PRICE_LOAD_PREDICTIONS_MANIFEST`를 빈 값으로 두지 않는다(`prod` 기동 실패, 그 밖은 `MANIFEST_NOT_SET`으로 실측도 적재하지 않음).

종료 코드와 판정 방법은 `SCRUM-72-be-batch-load.md` 9.2와 같다(0 성공, 1 기동·게이트 거부, 2 입력 거부, 3 실행 실패).

## 2. 받는 산출물

| | 운영 참고용 | 오프라인 실험용(기존) |
| --- | --- | --- |
| 몸통 `artifact_id` / `status` | `agrihungry-service-forecast-v1` / `SERVICE_REFERENCE` | `scrum70-offline-forecast-v1` / `OFFLINE_PROVISIONAL_NOT_FOR_SERVICE` |
| 몸통 `model_version`·`generated_at` | 필수, 머리와 같아야 함 | `null` |
| 구간 | 점마다 둘 다 숫자 또는 둘 다 `null` | 둘 다 `null`만 |
| 적재 경로 | v2 머리만 | v2 머리 또는 v1 실행 설정 |
| `prod` | 허용 | 거부 |
| `local`·`test` | 허용 | 허용(동작 변화 없음) |

- 머리는 기존 `agrihungry-forecast-batch-v2` 10키 그대로이고 `prediction_interval`은 `D1_D7_D14_D28`이다. `model_version`·`generated_at`은 배치 행에 저장한다. `evaluation_id`는 적재 기록에만 남는다.
- `batch_key`는 머리의 값을 그대로 쓴다. ML 계약의 형식은 `<model_version>-<yyyymmdd(기준일)>`이다. BE는 만들거나 형식을 대조하지 않는다.
- 구간 규칙: `0 < 하한 ≤ 예측 ≤ 상한`. 세 값 모두 같은 변환(범위 검사 → HALF_UP 소수 넷째 자리 → 0이 되면 거부). 순서는 원값으로 비교한다. 하나라도 어기면 **배치 전체**를 거부한다.
- BE는 몸통의 `interval` 선언(분위수 0.1·0.9)을 검사하지 않는다. 다른 분위수의 모델로 바뀌면 FE의 "10~90%" 표시와 어긋날 수 있어 ML·FE가 함께 확인해야 한다.
- 점 없이 사유(`internal_no_result_reason`)만 있는 시리즈는 결과 행이 없고 카탈로그도 조회하지 않는다. 점이 하나도 없으면 배치를 만들지 않는다(`NO_PREDICTION_POINTS`).
- horizon은 1·7·14·28만 받는다. 품목·지역·시리즈 **개수**는 BE가 정하지 않는다.

### 2.1 제공 목록·카탈로그 밖의 시리즈 (기존 규칙 그대로)

| 시리즈 | 적재 | I-4 |
| --- | --- | --- |
| 카탈로그에 있고 제공 목록에 있음 | 저장 | 표시 |
| 카탈로그에 있고 제공 목록에 없음 | 저장(적재기는 제공 목록으로 거르지 않음) | `ITEM_NOT_AVAILABLE_IN_REGION` |
| 카탈로그에 없거나 비활성인데 점이 있음 | **배치 전체 `FAILED`**(`REGION_NOT_IN_CATALOG`·`ITEM_OR_UNIT_NOT_IN_CATALOG`·`REGION_INACTIVE`·`ITEM_INACTIVE`) | 표시 안 함 |

ML의 품목을 늘릴 때는 **BE 카탈로그 등록이 먼저** 배포돼야 한다.

## 3. 거부 코드

| 코드 | 조건 | 배치 행 |
| --- | --- | --- |
| (기동 실패) | `prod`에서 `predictions.*`에 `manifest` 외의 설정, 빈 `manifest`, 기존 `prod` 조건 위반, 조회 라벨이 `D1_D7_D14_D28`이 아님 | 없음 |
| `PREDICTIONS_NOT_ALLOWED_IN_PRODUCTION` | 게이트를 지나온 `prod` 예측 설정이 머리 하나가 아님(두 번째 방어, 실측도 적재 안 함) | 없음 |
| `OFFLINE_ARTIFACT_NOT_ALLOWED_IN_PRODUCTION` | `prod`에서 실험용 산출물 | 없음 |
| `SERVICE_ARTIFACT_REQUIRES_MANIFEST` | 운영 참고용 몸통을 v1 실행 설정으로 적재 | 없음 |
| `INVALID_MODEL_VERSION`·`INVALID_GENERATED_AT` | 값이 없거나 형식 오류 | 없음 |
| `MODEL_VERSION_MISMATCH`·`GENERATED_AT_MISMATCH` | 몸통과 머리가 다름 | 없음 |
| 머리의 기존 코드 | `SCRUM-72-be-batch-load.md` 10.2 | 없음 |
| `INTERVAL_ONLY_ONE_BOUND` | 하한·상한 중 하나만 `null` | `FAILED` |
| `PREDICTION_OUTSIDE_INTERVAL` | `하한 ≤ 예측 ≤ 상한` 위반 | `FAILED` |
| `LOWER_BOUND_*`·`UPPER_BOUND_*` (`NOT_FINITE`·`NONPOSITIVE`·`OUT_OF_RANGE`·`ROUNDS_NONPOSITIVE`) | 숫자 아님·0 이하·`DECIMAL(14,4)` 초과·반올림 후 0 | `FAILED` |
| `UNSUPPORTED_ARTIFACT` | 모양이 다름(점에 `lower_bound`·`upper_bound` 키가 없는 경우 포함) | 몸통 머리 부분이면 없음, 점이면 `FAILED` |
| `BATCH_KEY_CONTENT_CONFLICT` | 같은 키, 다른 내용(점·구간·모델 버전·생성 시각·기준일) | 기존 행 불변 |
| `BATCH_KEY_NOT_RETRYABLE` | 같은 키의 배치가 `RUNNING`·`FAILED` | 기존 행 불변 |

### 3.1 재실행

- 같은 산출물 폴더를 다시 적재하면 쓰기 없이 성공(`UNCHANGED`).
- ML을 **새로 실행해** 같은 모델·기준일의 산출물을 만들면 `generated_at`이 달라 `BATCH_KEY_CONTENT_CONFLICT`다(값이 같아도). 재시도는 처음 만든 폴더로 한다.
- **`FAILED`가 된 키는 다시 쓸 수 없다.** 키가 모델·기준일로 정해지므로, 점 검사나 카탈로그에서 실패하면 원인을 고쳐도 그 모델의 그날 배치는 이 경로로 적재할 수 없다. 다음 기준일의 산출물을 적재하면 된다. 그날 것을 꼭 넣어야 하는 정리 절차(결과 0건인 `FAILED` 행 삭제)는 이 저장소에 없다(`docs/db/price.md` §8 #16).

## 4. 조회에서 보이는 것

- `lowerBound`·`upperBound`는 저장값을 `price`와 같은 정수 원 HALF_UP으로 낸다. 저장값이 없으면 `null`. 실험용 산출물은 구간을 저장할 수 없으므로 계속 `null`이다.
- 배치 선택·7일 표시 기한은 바뀌지 않았다(`price-read-api.md` 8.2). 따라서 **오늘 배치에서 빠진 시리즈는 7일 이내의 이전 배치 값이 그 `baseDate`로 보인다.** 적재가 며칠 끊겨도 7일까지는 마지막 배치가 보인다.

## 5. 되돌리기

| 목적 | 방법 |
| --- | --- |
| 예측 표시를 끈다 | `prod.env`에서 `APP_PRICE_READAPI_PREDICTIONINTERVAL` 줄을 지우고 `bash dc.sh up -d app`. I-4는 503, 출하 관찰 예측은 `DISABLED` |
| 적재를 멈춘다 | 1.2의 호출을 하지 않는다. 실측 호출은 그대로 |
| **이전 이미지로 롤백** | **위 줄을 먼저 지운다.** 이 변경 전 이미지는 `prod`에서 라벨이 있으면 기동에 실패한다 |
| 잘못 적재한 배치 | 삭제·정정 경로가 없다. 더 최신(`base_date`, `generated_at`) 배치가 우선하며, 급하면 표시를 끈다. 행 삭제나 백업 복원은 별도 판단이 필요하다 |

## 6. 테스트

테스트 입력 `src/test/resources/price/load/ml-service/`는 ML `a3cba7a`의 `src`·`config`를 임시 폴더에 풀어 `service_forecast.run`을 가짜 모델·지어낸 이력으로 실행해 만든 두 묶음(구간 있음 `interval`, 구간 없음 `point-only`; 28 시리즈 중 26개에 104점)이다. 파일 형식은 ML 코드의 출력이고 값·모델 이름은 합성이다(KAMIS 데이터·실제 모델 아님). 거부 사례는 이 파일을 복사해 한 곳을 바꾸고 머리의 해시를 맞춰 만든다.

### 6.1 실행 (로컬 Windows, 2026-12-11, 클래스 하나씩)

| 클래스 | 건수 |
| --- | --- |
| `ServiceForecastLoadTest`(신규) | 28 |
| `PriceLoadGateTest` | 88 |
| `PriceReadApiGateTest` | 66 |
| `ForecastArtifactTest` / `ForecastBatchManifestTest` / `PredictionLoadManifestTest` | 25 / 62 / 7 |
| `PricePredictionQueryServiceTest` / `PricePredictionControllerWebMvcTest` / `PriceReadApiDisabledWebMvcTest` | 12 / 6 / 2 |
| `PriceLoadRunOnceTest` / `PriceLoadRunOnceWebTest` | 14 / 1 |
| `ActualLoadScopeTest` / `ActualSnapshotReaderTest` / `WatchPriceReaderTest` | 7 / 25 / 4 |

347건 통과. 그 밖에 `spotless:check`, `scripts/verify/scrum72-price-load/dc_guard_test.sh`(37건), 새 compose 파일의 `docker compose config` 정적 해석(가짜 값: 값이 빠지면 거부, 채우면 성공, 덧붙이지 않으면 서비스·`APP_PRICE_*` 없음).

### 6.2 실행하지 않은 것

- Testcontainers 통합 테스트 전부(Docker 데몬 없음). 컴파일만 확인했다. 이 변경이 닿는 것: `ServiceForecastProductionIntegrationTest`(신규: `prod` 예측만 적재 → I-4 구간·7일 기한), `PricePredictionApiIntegrationTest`(구간 단언 변경), `PriceMapperIntegrationTest`, `PriceLoadIntegrationTest`, `PriceProductionLoadIntegrationTest`, `PriceLoadRunOnceIntegrationTest`. PR CI에서 확인해야 한다.
- 전체 `mvnw verify`, 이미지 빌드·컨테이너 기동, 실제 `docker compose run`, 실제 ML 모델 산출물의 적재, 운영 서버·DB.
