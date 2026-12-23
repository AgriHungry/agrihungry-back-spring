# SCRUM-94 BE: 실제 KAMIS 표본의 격리 수집 → 서비스 적재 → 가격 조회 API 대조

> 후속 결과 (2026-12-23 기준): 1장의 "서비스 카탈로그 14지역×2품목"과 "범위 밖: 예측 적재·I-4"는 2026-12-07 시점이다. 이후 제공 목록은 12품목으로 확장돼 166조합(`service-actual-v3`, 2026-12-11 승인)이 됐고, 예측 적재·I-4는 SCRUM-122로 구현돼 운영에서 `lgbm-price-v1` 예측을 제공한다(12월 16일 운영 확인에서 166조합의 예측 API 응답이 모두 200). 10장의 운영 적재 현황은 이 문서에서 직접 확인하지 않은 값이며, 운영 가격 화면·API는 12월 17~18일 운영 통합 QA의 5장(가격 보기)에서 확인됐다. 10장의 행 수 등 수치 자체는 별도로 재확인하지 않았다. [가격 조회 API](../price/price-read-api.md) · [SCRUM-122](SCRUM-122-service-forecast-load.md) · [운영 QA](https://app.notion.com/p/439790e5641881cd9883d81161428668)

- 실행일: 2026-12-07 (KST)
- 결과: 실제 KAMIS 표본 한 개를 일회용 MySQL에 **서비스 적재 경로**(`exit-after-load`)로 넣고 I-0~I-3 응답과 대조했다. **대조 3,930건, 불일치 0건.** 같은 표본의 재적재는 행 수·내용을 바꾸지 않았다.
- 이 문서에는 가격 원값이 없다(행 수·건수·날짜·해시만). 표본·수집 산출물·DB 덤프는 커밋하지 않았다.
- 아래 1~9장은 이 작업에서 직접 실행·확인한 것이다. **10장(운영 적재 현황)은 직접 확인한 것이 아니다.**

## 1. 목적과 범위

- 목적: `SCRUM-72-be-batch-load.md`의 서비스 적재기에 합성 입력이 아닌 실제 KAMIS 자료를 넣은 실행과, 적재 결과 ↔ 조회 응답 대조를 남긴다. `SCRUM-77-*`의 대조는 테스트 코드의 `FrozenRetailSeeder`로 넣은 것이라 서비스 적재기의 증빙이 아니다.
- 범위: 요청 기간 2026-11-27 ~ 2026-12-06(달력 10일), 서비스 카탈로그의 지역 14곳 × 품목 2개(양파 101, 사과 102), I-0~I-3.
- 범위 밖: 운영 서버·운영 DB, 예측 적재·I-4, 적재기·API 코드 변경, ML 저장소 변경, FE.

## 2. 환경

### 2.1 커밋·이미지·도구

| 항목 | 값 |
|---|---|
| BE 실행 코드 | `fde2e5e` (10장의 운영 BE 이미지와 같은 커밋). 이 문서의 브랜치 기준 `daf8fbf`와의 차이는 인증·회원 탈퇴 재인증(SCRUM-27)과 예측 v2 머리(SCRUM-71)이며 `price/mapper`·`price/service`·`price/controller`·`ActualLoadService`·`ActualSnapshotReader`·DB 마이그레이션은 같다. `daf8fbf`로는 이 실행을 하지 않았다 |
| ML 수집기 코드 | `origin/dev` `711562f`를 `git archive`로 임시 폴더에 풀어 그 `Dockerfile`로 빌드. 운영 수집기 커밋 `781c11a`와 `collection/`·`preprocessing/`·`daily_cli.py`·`config/`·`Dockerfile`·`uv.lock`의 차이 없음. ML 사용자 checkout은 수정하지 않았다 |
| BE 이미지 | `scrum94-be:fde2e5e`. jar는 호스트에서 `./mvnw -DskipTests package`(SHA-256 `d3891461227bbe3971b2bffeeb5a85564e3469807e206dbc0484557f3e4f058e`), 이미지는 저장소 `Dockerfile`의 **실행 단계만** 같게 만들었다(차이는 `COPY` 출처). 운영 이미지와 같은 바이너리가 아니다 |
| 기반 이미지 | `mysql:8.4`(8.4.13), `redis:7.4`(7.4.12), `eclipse-temurin:25-jre`, `python:3.13-slim`(수집기 Python 3.13.18) |
| 호스트 도구 | Windows 10, Docker Engine 28.0.1, Compose v2.33.1, Temurin JDK 25.0.5.1, Maven 3.10.2(wrapper), Python 3.12.10(대조 스크립트) |

### 2.2 접속 대상(격리)

| 대상 | 값 |
|---|---|
| compose 프로젝트 | `scrum94iso` (새 볼륨 `scrum94iso_mysql-data`·`scrum94iso_redis-data`, 네트워크 `scrum94iso_default`) |
| MySQL | 컨테이너 `scrum94iso-mysql-1`, **호스트 포트 공개 없음**. 앱 접속 URL `jdbc:mysql://mysql:3306/agrihungry`(위 네트워크 안의 이름) |
| Redis | 컨테이너 `scrum94iso-redis-1`, 호스트 포트 공개 없음 |
| BE | 컨테이너 `scrum94iso-app-1`, `127.0.0.1:18094` |
| 외부 호출 | 수집기 컨테이너의 KAMIS 요청뿐 |

- 호스트에는 이 작업 전부터 3306을 듣는 MySQL 프로세스가 있었다. 접속하지 않았다.
- 비밀번호·JWT 키는 이 실행용으로 새로 만든 임시 값이며 실행 뒤 지웠다.
- 메모리: BE JVM은 한 번에 하나만 띄웠다(`app`을 멈춘 뒤 `price-load`). 한도는 app 640m, MySQL 600m, Redis 96m.

### 2.3 운영 구성과 다른 점

- `deploy/compose.prod.yaml` + `deploy/compose.price-load-once.yaml`을 **고치지 않고** 썼고 `-p scrum94iso`와 임시 `prod.env`를 줬다. `dc.sh`(Caddy·HTTPS 계층)는 쓰지 않았다.
- 저장소 밖의 override 파일 하나로 `app`의 포트를 `127.0.0.1:18094`로 바꾸고 조회 API 설정 세 개를 줬다. `price-load` 서비스는 override하지 않았다.
- `price-load`는 Flyway를 검증만 하므로 먼저 `app`을 한 번 띄워 빈 DB에 마이그레이션 15건을 적용했다.
- `PRICE_LOAD_PRODUCTION_APPROVAL=scrum94-isolated-20261207`은 `prod` 게이트를 통과시키기 위한 격리 실행 표지다. **운영 적재 승인이 아니다.**

## 3. 실행한 명령

비밀 값은 변수 이름만 적는다. KAMIS 인증값(`KAMIS_CERT_KEY`, `KAMIS_CERT_ID`)은 ML checkout의 `.env.local`을 `--env-file`로 넘겼고 출력·기록하지 않았다.

```bash
# $ML_ENV_FILE=ML checkout의 .env.local, $WORK=저장소 밖 임시 폴더
# 1) 수집기
git -C <ML checkout> archive origin/dev | tar -x -C $WORK/ml-src
DOCKER_BUILDKIT=0 docker build --memory 512m -t scrum94-collector:711562f $WORK/ml-src
docker run --rm --name scrum94-collector --memory 256m --env-file "$ML_ENV_FILE" \
  --mount type=bind,source=$WORK/collect,target=/out \
  scrum94-collector:711562f kamis-daily --start 2026-11-27 --end 2026-12-06 --out-root /out
# manifest.json, market_rows.csv를 $WORK/snapshot에 복사

# 2) 일회용 DB·Redis·스키마 ($WORK/deploy에 compose 파일 두 개, 임시 prod.env·secrets, compose.iso.yaml)
C="docker compose -p scrum94iso --env-file prod.env -f compose.prod.yaml -f compose.iso.yaml"
$C up -d --wait mysql redis
$C up -d --no-deps app      # Flyway 적용, health UP 확인
$C stop app

# 3) 서비스 적재 (같은 명령 두 번)
export PRICE_LOAD_SNAPSHOT_HOST_DIR=$WORK/snapshot PRICE_LOAD_REPORT_HOST_DIR=$WORK/reports \
  PRICE_LOAD_CALC_RULE_VERSION=REGION_MEDIAN_V1 PRICE_LOAD_PRODUCTION_APPROVAL=scrum94-isolated-20261207
docker compose -p scrum94iso --env-file prod.env -f compose.prod.yaml -f compose.price-load-once.yaml \
  run --rm --no-deps price-load

# 4) 조회·대조 (S=scripts/verify/scrum94-real-sample)
$C up -d --no-deps app
$C exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" --default-character-set=utf8mb4 -N -B agrihungry -e "$1"' sh "$(cat $S/dump_actuals.sql)" > $WORK/actuals.tsv
# dump_markets.sql도 같은 방법으로 $WORK/markets.tsv
python -I $S/crosscheck.py --market-rows $WORK/snapshot/market_rows.csv \
  --catalog $WORK/ml-src/config/kamis_service_catalog.json \
  --actuals-tsv $WORK/actuals.tsv --markets-tsv $WORK/markets.tsv \
  --base-url http://127.0.0.1:18094 --from 2026-11-27 --to 2026-12-06

# 5) 정리
$C down -v
```

`compose.iso.yaml`(저장소 밖):

```yaml
services:
  app:
    ports: !override
      - "127.0.0.1:18094:8080"
    environment:
      APP_PRICE_READAPI_ENABLED: "true"
      APP_PRICE_READAPI_AVAILABILITY_SOURCE: service-list
      APP_PRICE_READAPI_DATAORIGIN: kamis
```

## 4. 수집 요약

| 항목 | 값 |
|---|---|
| 실행 | `kamis-daily` 한 번, 2026-12-07 16:51:21 ~ 16:52:16 KST, 종료 코드 0, `SNAPSHOT_CREATED`. 재수집 없음 |
| run_id | `daily_20261127_20261206_20261207T075121Z` |
| 요청 기간 | 2026-11-27 ~ 2026-12-06 |
| 행이 있는 조사일 | **5일**: 11-27, 11-30, 12-01, 12-02, 12-03 |
| 지역·품목 | 14 × 2 = 조회 28건 |
| 실제 요청 수 | **28건**(예산 90), 재시도 0 |
| 결과 코드 | HTTP 200 28건, KAMIS `000` 28건, `001`·실패·보류 0건 |
| 원천 행 | 500 = 시장 220 + 평균 140 + 평년 140 |
| 시장 행 | 220 = 유효 219 + `-` 1, 격리 0, 요청 범위 밖 0 |
| 시장 코드 | 행 기준 `OFFICIAL_TABLE` 70, `UNKNOWN` 150 |

- 11-28·29, 12-05·06은 주말이다. **평일인 12-04의 행도 수집 시점의 응답에 없었다**(시장·평균·평년 행 모두). 이유(미게시 등)는 확인하지 않았다.

## 5. 표본 식별

| 파일 | 데이터 행 | SHA-256 |
|---|---:|---|
| `manifest.json` | — | `0c5f46351357ea57383791cfad8a7e473d41586760ba44942ba5ea4510260453` |
| `market_rows.csv`(적재 입력) | 220 | `7379de3af1052dbc904934e13022ae66f131e2ca8bca281d17f49ce7dc23cce6` |
| `market_observations.csv`(적재기는 읽지 않음) | 219 | `50314028e5f5571a8151be70211f9c28411f47b49c45d22fc47e40d5bf38cbbc` |

- 카탈로그 `scrum41-service-regions-v1`, 파일 SHA-256 `99f87c6c5930eef0bcb2fa2eef5d80280c10836eb49ced8af587ece4dd843294`.
- `manifest.json`과 `market_rows.csv`의 해시는 적재 기록(`result.json`)의 `manifestSha256`·`marketRowsSha256`과 같다.

## 6. 적재 결과

| 항목 | 1차 | 2차(같은 표본) |
|---|---|---|
| 종료 코드 | 0 | 0 |
| `outcome` | `SUCCEEDED` | `SUCCEEDED` |
| loadId | `20261207T165941-actuals-2e7bda2f-…` | `20261207T170002-actuals-1aa98d61-…` |
| `marketRows` / `days` | 220 / 140 | 220 / 140 |
| `seriesLoaded` / `seriesSkipped` / `listSeriesNotInSample` / `daysSkipped` | 28 / 0 / 0 / 0 | 28 / 0 / 0 / 0 |
| `inserted` / `recovered` / `unchanged` / `marketsInserted` | 140 / 0 / 0 / 22 | 0 / 0 / 140 / 0 |

선언 값: `dataOrigin=KAMIS`, `calcRuleVersion=REGION_MEDIAN_V1`, `scope=service-list`, `listVersion=service-actual-v2`. 적재 컨테이너 로그에는 Flyway 검증 15건 성공, `Tomcat started on port -1`(수신 포트 없음)이 있었다.

테이블별 행 수와 전체 열(`created_at`·`updated_at` 포함) 덤프의 SHA-256. 1차 뒤와 2차 뒤가 **같다**.

| 테이블 | 행 수 | SHA-256(1차 뒤 = 2차 뒤) |
|---|---:|---|
| `price_daily_actual` | 140 | `4979967fa8b9baf5991696d904a3bd7a95ea18853bc40b85b170698f5a19e232` |
| `price_daily_actual_market` | 219 | `ddf6696555a0d93c17529272d7d9706661517a02d2a90e500a7b50be368673fa` |
| `price_source_market` | 22 | `5a95c84007884fd741ea9e6a1c7b3832f76aa60e37349263111325dbb8371920` |

`price_region` 14행·`price_item` 2행은 마이그레이션이 넣은 것이다. 적재 전 I-2는 `baseDate:null, items:[]`였다.

## 7. 대조

### 7.1 방법

`scripts/verify/scrum94-real-sample/crosscheck.py`(표준 라이브러리만, BE 코드를 쓰지 않음):

1. `market_rows.csv`에서 지역·품목·날짜별 대표값을 다시 계산한다. ML `region_daily`의 규칙: 유효 시장 가격의 정확한 중앙값, `-`는 세기만 하고 중앙값에 넣지 않음, 전부 `-`면 `MISSING`, 원천 행이 없는 날은 만들지 않음.
2. 표본 ↔ DB: 날짜 집합, 상태, 저장값(반올림 전), 유효·결측 시장 수, 사용 시장 집합(코드 상태·코드·이름), `calc_rule_version`.
3. 표본 ↔ API, DB ↔ API를 각각 한 번씩: 표시 규칙(`docs/price/price-read-api.md` 2·3.1장: 정수 원 HALF_UP, 직전 `TRADED`와 표시 정수의 차이, 증감률 소수 첫째 자리 HALF_UP)을 적용해 I-0~I-3과 비교한다. I-3은 전체 기간과 **하루짜리 기간 10일치**를 계열마다 호출한다.
4. 불일치는 키와 필드 이름만 출력한다.

### 7.2 결과: 3,930건, 불일치 0

| 대조 | 건수(표본↔API) | 건수(DB↔API) | 불일치 |
|---|---:|---:|---:|
| I-0 지역(상태 코드·14곳의 코드·이름·순서) | 16 | 16 | 0 |
| I-1 품목(지역 생략 + 14곳) | 30 | 30 | 0 |
| I-2 최신(14곳 × 2품목, 기준일·값·상태·비교) | 252 | 252 | 0 |
| I-3 응답 틀·`latest`·비교·날짜 목록(28계열) | 336 | 336 | 0 |
| I-3 일별 값·상태(140 계열·날짜) | 140 | 140 | 0 |
| I-3 하루 기간(28계열 × 10일) | 840 | 840 | 0 |
| 표본 ↔ DB | 702 | | 0 |

| 해시(정렬한 `지역\|품목\|날짜\|상태\|…` 줄의 SHA-256) | 값 |
|---|---|
| 저장값·시장 수: 표본 재계산 = DB | `ea40ed6163398e607541f400976bd7cf828ece33e207a248ff51f2ac2944fc58` |
| 표시값: 표본 재계산 = DB = I-3 응답 | `16f61a6d477e02cf3807f1e26d9323f74fe68f0a056ee8845cad1e6f8bf27655` |

- 대조 도구가 불일치를 잡는지의 확인: DB 덤프 사본의 가격 한 칸을 바꿔 실행하면 종료 코드 1, 불일치 3건(`sample-vs-db`, `db/I-3-daily`, `db/I-3-one-day`의 같은 키)이었다. 사본은 지웠다.
- 응답 공통: `source=KAMIS`(선언 값), `priceType=RETAIL`, `currency=KRW`, `collectedAt=null`.

### 7.3 결측·휴장·`-`·코드 없는 시장

| 경우 | 이 표본에서 | 응답·저장 |
|---|---|---|
| `-` 시장 | 1행(포항 `3711`, 사과, 12-03. 시장 2곳 중 1곳) | 그날은 `TRADED`, 남은 유효 시장 값. DB `missing_market_count=1`. 응답에는 결측 시장 수가 없다 |
| 그날 전부 `-`(`MISSING`) | **0건** | **실제 자료로 확인하지 못함** |
| 원천 행이 없는 날(주말, 12-04) | 계열마다 5일 | 행 없음. I-3 `prices`에 항목이 없고 하루 기간 요청은 `prices:[]`, `latest`는 12-03 |
| `COLLECTION_FAILED`·`CLOSED`·`NO_TRADE` | 0건 | 확인하지 못함(이 입력으로 만들지 않는 값) |
| 코드 없는 시장(`UNKNOWN`) | DB 시장 22곳 중 `UNKNOWN` 15, `CONFIRMED` 7. 시장 전부가 `UNKNOWN`인 지역 10곳: 새 지역 9곳과 강릉 | `market_code` NULL·원문 이름으로 저장, 대표값에 포함. 응답에는 시장 정보가 없어 `UNKNOWN` 여부가 드러나지 않는다 |
| 중앙값이 x.5인 날 | **0건** | HALF_UP 경계는 이 표본으로 확인하지 못함 |

## 8. 관찰한 것

결함으로 판정한 것은 없고 코드는 바꾸지 않았다.

- 12-04(금) 행이 수집 시점에 없었다(4장).
- 예측 라벨이 없을 때의 I-4 호출은 의도된 503(`PRICE_API_UNAVAILABLE`)이었다. 첫 실행의 `app` 로그에 `ERROR` 줄이 1건 있었는데 내용을 보기 전에 컨테이너를 지웠다. 같은 표본으로 I-4 호출 없이 다시 실행한 로그에는 `ERROR`가 0건이었다. `GlobalExceptionHandler`는 5xx 업무 예외를 `ERROR`로 기록하므로 그 1건은 I-4 503으로 **추정**한다(직접 확인하지 못함).

## 9. 확인하지 못한 것, 재현 방법

### 9.1 확인하지 못한 것

- `MISSING`·`COLLECTION_FAILED` 응답, x.5 반올림, 증감의 장기 비교(표본의 조사일 5일 안에서만 비교).
- 12-04 이후 자료, 2022년부터의 과거 구간, 운영 DB의 행과 응답(운영에 접속하지 않았다).
- 실패 종료 코드(2·3)의 `docker compose run` 전달, 값이 바뀐 재수집의 거부(`UNAPPROVED_ACTUAL_CHANGE`)를 실제 자료로 실행하는 것.
- 공식 `Dockerfile` 전체 빌드, `dc.sh` 경유, Linux 호스트의 마운트 권한(uid 10001).
- `kamis-daily`가 만든 값이 KAMIS 화면의 값과 같은지(수집기 출력부터 대조했다). 원천 응답 → 표본 변환은 ML의 책임 범위로 두고 다시 계산하지 않았다.
- 전체 `./mvnw verify`, GitHub CI.

### 9.2 재현

- 3장의 명령을 순서대로 실행한다. **다시 수집하면 해시가 달라질 수 있다**(원천의 정정·추가 게시). 이 문서의 해시를 재현하려면 5장의 두 파일이 필요하며 저장소에는 없다(작업 호스트의 임시 폴더에만 있어 지워질 수 있다).
- 같은 날 같은 표본으로 2~5단계를 새 DB에서 두 번 더 실행했다(KAMIS 호출 없음, 두 번째는 커밋한 최종 스크립트). 두 번 모두 적재 종료 코드 0·0, `inserted=140` → `unchanged=140`, 행 수 140·219·22, 두 적재 사이 내용 불변, 대조 3,930건 불일치 0, 7.2의 두 해시 동일(대조 출력의 첫 실행과의 차이는 JSON 키 순서뿐이며, 첫 재실행 뒤 스크립트가 키를 정렬하도록 고쳤다). 6장의 테이블 덤프 해시는 id·시각이 들어 있어 실행마다 다르다.

### 9.3 정리

`scrum94iso`의 컨테이너 3개(`mysql`·`redis`·`app`), 일회성 `price-load`·`scrum94-collector` 컨테이너(`--rm`), 볼륨 2개, 네트워크 1개를 지웠다. 임시 비밀 파일도 지웠다. 이 작업이 빌드하거나 내려받은 이미지(`scrum94-be`, `scrum94-collector`, 그 중간 계층, `eclipse-temurin:25-jre`, `ghcr.io/astral-sh/uv:0.8.22`)도 지웠다. 이 작업 전부터 있던 컨테이너·볼륨·프로세스는 건드리지 않았다.

## 10. 운영 적재 현황 (마스터가 2026-12-07 운영에서 확인)

> 이 절은 **마스터가 2026-12-07 운영에서 직접 확인·실행한 내용을 작업 지시로 전달받아 옮긴 것**이다. 이 작업은 운영 서버·운영 DB에 접속하지 않았고 아래를 확인하지 않았다. 상세 기록은 Jira SCRUM-41의 2026-12-07 댓글에 있다고 전달받았다(이 작업에서 읽지 않음).

- 적재 경로: 운영 서버의 일일 배치(ML 수집기 이미지의 `kamis-daily` → BE `compose.price-load-once.yaml`)와 2026-12-07의 지역 추가 소급 적재.
- 2026-12-07 16:50 KST 조회: `price_daily_actual` 23,209행, 조사일 2022-11-30 ~ 2026-12-03, 지역 14곳, 품목 2개(양파 101·사과 102).
- 가격 조회 API 운영 활성(`service-list`, `kamis`).
- BE 이미지 `fde2e5ea07b2`, 수집기 이미지 ML `781c11a`.
- 소급 적재 전에 DB 백업을 만들었다.

이 문서의 1~9장 대조는 격리 DB의 표본에 대한 것이며 **운영 DB의 23,209행을 검증한 것이 아니다.**
