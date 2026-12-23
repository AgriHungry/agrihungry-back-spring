# SCRUM-77 고정 소매 표본의 가격 API 인수 재현

> 후속 결과 (2026-12-23 기준): 이 문서의 한계(5·7장의 서비스 적재 경로·제공 목록·`itemId` 미정, `prod`에서 켜면 기동 거부, I-4 범위 밖)는 2026-12-03~04 시점이다. 이후 서비스 적재 경로(SCRUM-72)가 구현돼 운영 일일 배치로 실측이 적재되고, 제공 목록은 14지역×12품목 중 166조합(`service-actual-v3`, 2026-12-11 승인)이며, `prod` 켜기 조건을 갖춰 가격 조회 API가 운영에서 활성화됐고 I-4 예측도 제공된다(SCRUM-122). 서비스 산출 규칙 이름은 `REGION_MEDIAN_V1`이다. `collectedAt`은 계속 `null`이고 KAMIS 이용·재배포 조건은 여전히 미확인이다([README 15장](../../README.md#알려진-한계-및-후속-과제)). [가격 조회 API](../price/price-read-api.md) · [SCRUM-72](SCRUM-72-be-batch-load.md)

- 작성 2026-12-03. 기준: BE `dev` `58e7d12` + PR #16 head `28d7df6`의 로컬 병합. 표본 문서·코드 대조는 agrihungry-ml `dev` `b247450`.
- **범위: 격리된 일회용 DB에서 과거 고정 표본이 I-0~I-3을 통과하는지의 재현.** 운영 배포·실서버 시연·실시간 가격·공동 인수가 아니며 SCRUM-77·SCRUM-41 완료 근거가 아니다.
- KAMIS 호출 0, 표본 수정·복사 커밋·외부 업로드 0. 이 저장소에는 표본의 가격 값이 없다(파일 해시·행 수·대조 해시만 있다).
- **2026-12-04 추가:** 최근 소매 표본(2026-11-28~12-03)을 같은 도구에 고정했다. 검증·실행 기록은 `SCRUM-77-recent-retail-sample.md`.
- **2026-12-04 갱신:** 이 검증(커밋 `6b58665`, `dev`에 병합되지 않았던 것)을 `dev` `58fdcb9`에서 분기한 브랜치로 `cherry-pick -x`했다. 1·2·5장은 당시 내용이며, 바뀐 점은 3장 4단계, 6·7장이다. 4장은 당시 실행 기록이다. FE 초안 PR #33과의 대조는 6·9장이다.

## 1. 표본 위치와 이용 조건

| 항목 | 내용 |
| --- | --- |
| 표본 | agrihungry-ml의 git 무시 경로 `data/processed/frozen/scrum39_20261130_market_v1/`(`manifest.json`·`market_rows.csv`·`market_observations.csv`). GitHub에서 받을 수 없다 |
| 원본 | 같은 저장소의 `data/raw/kamis_runs/history_20221130_20261129/`(`run.json`·`catalog.json`·`checkpoint.json`·`raw/` 응답 120개와 요청 manifest) |
| 관련 ML 문서 | `docs/scrum39-sample-findings.md`(표본·해시), `docs/price-db-adapter-mapping.md`(BE 스키마 대응), `docs/price-contract-reconciliation.md`, `docs/scrum70-output-evidence.md` |
| **이용·재배포 조건** | **확인되지 않음.** ML `docs/price-data-contract.md` 3·9.2장은 KAMIS 이용·재배포 조건을 "미정"으로 적고, `scrum70-output-evidence.md`는 그 이유로 가격 값을 커밋하지 않았다. 두 저장소는 공개이며 GitHub가 인식한 라이선스 파일이 없다 |

그 결과 표본·파생 가격 값은 이 저장소, CI, 아티팩트에 올리지 않는다. CI는 합성 표본만 쓴다.

## 2. 증명된 것 (읽기 전용 확인)

| 주장 | 근거 |
| --- | --- |
| 고정 바이트 | `manifest.json` `572db455…6ee1`, `market_rows.csv` `c29097fd…2a2d`, `market_observations.csv` `4be72212…2dad9`. ML 문서 기록과 같음 |
| 소매(RETAIL) | manifest·run 카탈로그의 원천 `periodRetailProductList`·`RETAIL`·KRW·`p_convert_kg_yn=N`. 요청 manifest 120개의 `action`도 같고 HTTP 200·결과 코드 `000` |
| 원본 연결 | 원본 응답 120개와 run 파일 3개의 SHA-256이 manifest와 같음. `market_rows.csv` 17,427행 모두 원본 응답의 같은 위치 행(품목·품종 표기·지역·시장·날짜·가격 문자열)과 같고, 응답이 되돌려준 지역·부류·품목·품종·등급 코드와 기간에 들어감 |
| 지역 | 3211 춘천, 3214 강릉, 3311 청주, 3511 전주, 3711 포항 (응답 `countyname` 일치) |
| 품목·단위 | 200/211/03/04 배추 가을 상품 `1포기` · 200/231/03/04 무 가을 상품 `1개` · 200/245/00/04 양파 상품 `1kg` · 400/411/05/04 사과 후지 상품 `10개`. 단위는 응답 `kindname` 괄호와 일치, 등급명은 run 카탈로그(공식 코드표 전사) |
| 날짜 | 원천 조사일 2022-11-30–2026-11-27. 20개 지역×품목, 지역·품목·날짜 9,995건(모두 유효 가격 있음), 유효 시장 관측 16,213, `-` 1,214 |
| 시장 코드 | run 카탈로그의 지역+시장명 일치만 사용(10개). 강릉 `C-유통`(398행)은 코드 없음 → `UNKNOWN`·`market_code NULL` 그대로 |
| 수집 시각 | 원본 요청 manifest에는 요청 시각이 있다(2026-11-30 10:49–10:55 KST). **BE 스키마에 저장 위치가 없어 적재하지 않았고 API `collectedAt`은 `null`이다** |

## 3. 인수 절차 (테스트 코드)

`src/test/java/com/agrihungry/price/acceptance/`. 서비스 적재기가 아니며 `main` 코드·스키마·설정은 바꾸지 않았다.

1. `FrozenRetailSample`: 2장의 해시·원천 선언·행·코드 대조를 다시 하고(하나라도 다르면 거부) ML `REGION_MEDIAN_V1_PROVISIONAL`과 같은 대표값을 만든다. 요청 manifest 120개의 확인(`action`·HTTP 상태·결과 코드·요청 시각)은 이 작업에서 한 번 한 것이며 이 클래스는 다시 보지 않는다(그 파일들은 표본 manifest의 해시 대상이 아니다).
2. 새 일회용 MySQL(Flyway)에 지역·품목·원천 시장·실측·사용 시장을 넣는다. 가격 자료 테이블이 비어 있지 않거나 카탈로그가 초기 행 그대로가 아니면 중단한다. (2026-12-05 SCRUM-41부터 마이그레이션이 지역 5·품목 2행을 넣으며, 같은 지역·품목은 그 ID(양파 101·사과 102)를 다시 쓰고 나머지만 1부터 넣는다. 이 문서의 실행 기록은 변경 전의 id 1~4 기준이고, 변경 뒤 실제 표본으로는 다시 실행하지 않았다.)
3. DB를 다시 읽어 대표값 대조 해시를 확인한다. 적재 코드는 `FrozenRetailSeeder`이며 6장의 시연 서버와 같이 쓴다.
4. test 프로필에서 가격 API를 켜고(`data-origin`: 실제 표본 `kamis`, 합성 `synthetic` — 응답 `source`도 대조) 일회용 허용 목록(5×4)으로 I-0·I-1을 대조한 뒤, I-2·I-3 응답 전체(일별 상태·표시가, 최신값의 직전 거래가 비교)의 대조 해시를 확인한다. `collectedAt`은 `null`이어야 한다.

두 대조 해시(`Pins.SCRUM39`)는 BE 코드가 아니라 ML `region_daily.py`로 집계하고 HALF_UP 표시·D33 비교를 별도 Python 스크립트로 계산한 기대값이다(스크립트는 커밋하지 않음). 같은 계산의 부수 확인: 중앙값이 x.5인 날 20, UNKNOWN 시장이 유효 값에 포함된 날 169로 ML 문서 수치와 같다.

### 실행 (표본을 가진 사람, 자기 PC의 일회용 컨테이너)

Docker가 필요하다. DB·Redis는 Testcontainers가 새로 만들고 끝나면 없앤다. KAMIS·기존 DB에는 연결하지 않는다.

```powershell
$ml = '<agrihungry-ml 경로>'
$env:PRICE_ACCEPTANCE_SNAPSHOT_DIR = "$ml\data\processed\frozen\scrum39_20261130_market_v1"
$env:PRICE_ACCEPTANCE_RUN_DIR      = "$ml\data\raw\kamis_runs\history_20221130_20261129"
.\mvnw.cmd -B test "-Dtest=RealSamplePriceAcceptanceIntegrationTest"
Remove-Item Env:PRICE_ACCEPTANCE_SNAPSHOT_DIR, Env:PRICE_ACCEPTANCE_RUN_DIR
```

통과 기준: `Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`. `Skipped: 1`은 경로 변수가 없어 **검증하지 않은 것**이다. 실패 출력과 `target/`에는 표본 값이 들어갈 수 있으므로 공유하지 않는다.

## 4. 이 작업에서 실행한 것

| 실행 | 결과 |
| --- | --- |
| Docker 불필요 가격 테스트(`FrozenRetailSampleTest` 5건 포함) | 78건 통과. 실제 표본 테스트는 경로 미지정으로 1건 skipped |
| **실제 표본** 3장 절차, 별도로 띄운 일회용 loopback MySQL 8.4.11 | **통과**(2026-12-03). 실측 9,995행·사용 시장 16,213행·원천 시장 11(UNKNOWN 1)·`collection_ref` 0 |
| 합성 표본 같은 절차, 같은 일회용 MySQL | 통과 |
| `spotless:check`, 커밋 훅 규칙 테스트 | 통과 |

위 두 DB 실행은 작업 환경에서 Docker 데몬을 쓰지 않아, 공통 절차(`AbstractFrozenRetailPriceAcceptance`)를 상속한 **커밋하지 않은 임시 클래스**(접속 정보만 다름, Redis 없음)로 했다. 실행 뒤 MySQL을 종료하고 데이터 디렉터리를 지웠다.

**실행하지 않은 것:** 커밋된 `SyntheticPriceAcceptanceIntegrationTest`·`RealSamplePriceAcceptanceIntegrationTest`의 Testcontainers 실행, 병합 커밋의 전체 `./mvnw verify`·기존 가격 통합 테스트·`PriceSchemaTest`, GitHub CI(푸시하지 않음). 합성 검증은 푸시 뒤 기존 `ci`의 `./mvnw -B verify`에서 돌도록 되어 있으며 워크플로는 바꾸지 않았다.

## 5. 남은 한계와 필요한 입력

| 막힌 것 | 필요한 입력·작업 |
| --- | --- |
| 표본·가격 값의 공유, 외부에 보이는 시연 | KAMIS 이용·재배포·출처 표시 조건을 공식 약관에서 확인한 기록과 팀 결정(시연 화면 공개 포함) |
| 실행 중인 서버에서의 시연 | 로컬 PC의 일회용 서버는 6장. 공개·통합 환경의 시연은 7장의 입력이 필요하다 (`docs/price/price-read-api.md` 0.1) |
| 서비스 `itemId`·운영 지역×품목 목록 | 여기의 id 1~4와 허용 목록은 일회용. 공통 `price_item` 값, BE 버전 관리 목록(SCRUM-44/69), 게시글 카탈로그 정합 |
| 서비스 산출 규칙 | `REGION_MEDIAN_V1_PROVISIONAL`은 실험용 이름. 서비스 `calc_rule_version`은 2026-12-05 `REGION_MEDIAN_V1`로 결정(실행 설정으로 준다). 이 인수의 적재 값은 바꾸지 않았다 |
| `collectedAt` | 수집 실행 식별자·시각의 저장 위치와 발급 규칙(BE B1, ML A10). 근거는 원본 manifest에 있으나 정의 전에는 넣지 않음 |
| 시장 관측일 | `-` 행 포함 여부(A2). 여기서는 `NULL` |
| 최신성 | 마지막 원천 날짜 2026-11-27. 이후 가격은 새 고정 표본(새 수집 승인)이 필요하며 "현재 가격"으로 설명하지 않는다 |
| 품목 범위 | 4개 품목의 한 품종·등급. 배추·무 `가을`, 사과 `후지`는 계절 구간이 비어 있음 |
| 다루지 않음 | I-4 예측, `MISSING`(표본의 지역 대표값에는 0건, 합성으로만 확인)·`COLLECTION_FAILED`, FE 연동, 인증이 필요한 흐름 |

응답의 `source`는 켠 쪽의 자료 출처 선언(`docs/price/price-read-api.md` 0.3)이고 `priceType=RETAIL`은 코드 상수다. 소매가라는 근거는 이 필드가 아니라 2장의 검증 사슬이다.

## 6. 로컬 시연 서버 (2026-12-04, `PriceDemoServer`)

3장의 절차는 테스트 안에서만 DB를 만들고 끝난다. FE를 붙여 보려면 떠 있는 BE가 필요해서 **테스트 코드**에 실행 진입점을 더했다. 서비스 적재기·배포 수단이 아니다.

- 새 MySQL 8.4·Redis 7.4 컨테이너를 만들고(라벨 `com.agrihungry.price-demo.run=<실행 id>`, 호스트 포트는 `127.0.0.1`에만, MySQL 비밀번호는 실행마다 생성) Flyway 적용 → 표본 검증·적재 → 저장 행 대조 뒤 BE를 `127.0.0.1:18080`(`PRICE_DEMO_PORT`)에 연다. 접속 정보는 `@ServiceConnection`이라 셸의 `DB_URL` 등 기존 설정이 쓰이지 않는다.
- 자료와 `source` 선언은 묶여 있다. 표본 경로 환경 변수가 없으면 합성 자료·`SYNTHETIC`, 둘 다 있으면 `Pins.REAL_SAMPLES`(이 표본 `SCRUM39`, 2026-12-04 최근 표본 `SCRUM77_20261204`) 중 `manifest.json` 해시가 같은 표본만·`KAMIS`. 하나만 있거나 해시가 다르면 기동하지 않는다.
- 허용 목록, 그리고 초기 카탈로그(101·102)에 없는 품목의 `itemId`는 이 실행에서만 뜻이 있다. 합성 자료의 I-0에는 초기 지역 5곳(품목 없음)도 나온다. 게시글 품목(`app.community.items`)은 설정하지 않는다(B2). I-4 예측 경로는 없다.

두 모드는 BE의 자료와 FE의 설정이 짝이어야 한다. FE는 한 모드에서 한 가지 `source`만 받는다.

| 모드 | BE 자료 → `source` | FE의 `AGRIHUNGRY_DEV_SYNTHETIC_PRICE` | 필요한 FE |
| --- | --- | --- | --- |
| **합성** | 표본 경로 변수 둘 다 없음 → `SYNTHETIC` | `true` | 초안 [PR #33](https://github.com/AgriHungry/agrihungry-front/pull/33)(미병합). 자세한 안내는 그 브랜치의 `docs/synthetic-price-local-demo.md` |
| **실제 고정 표본** | 표본 경로 변수 둘 다 있음 → `KAMIS` | `false` (일반 live) | live 모드가 있는 FE |

FE 공통: `VITE_USE_MOCK=false`, `VITE_PRICE_API=live`, `AGRIHUNGRY_DEV_API_PROXY_TARGET=<BE 배너의 주소>`. 개발 서버 전용이며 `--host`로 외부에 열지 않는다. `build`·`preview`·배포용 설정이 아니다.

### 합성 자료

```powershell
# 창 1: BE 저장소 루트. 표본 경로 변수가 남아 있지 않아야 합성 자료가 된다.
Remove-Item Env:PRICE_ACCEPTANCE_SNAPSHOT_DIR, Env:PRICE_ACCEPTANCE_RUN_DIR -ErrorAction SilentlyContinue
.\mvnw.cmd -B spring-boot:test-run "-Dspring-boot.run.main-class=com.agrihungry.price.acceptance.PriceDemoServer"
# 배너의 "DATA : SYNTHETIC"을 확인한 뒤

# 창 2: FE PR #33 브랜치의 저장소 루트(의존성이 없으면 npm.cmd ci)
$env:VITE_USE_MOCK='false'; $env:VITE_PRICE_API='live'
$env:AGRIHUNGRY_DEV_API_PROXY_TARGET='http://127.0.0.1:18080'
$env:AGRIHUNGRY_DEV_SYNTHETIC_PRICE='true'
npm.cmd run dev -- --strictPort   # http://localhost:5173/prices
```

### 실제 고정 표본 (표본을 가진 사람의 PC에서만)

**이용·재배포 조건이 확인되지 않았다(1장). 화면 공유·녹화·발표·배포·외부 게시에 쓰지 않는다.** 현재 가격도 아니다(마지막 조사일 2026-11-27).

```powershell
# 창 1: BE 저장소 루트
$ml = '<agrihungry-ml 경로>'
$env:PRICE_ACCEPTANCE_SNAPSHOT_DIR = "$ml\data\processed\frozen\scrum39_20261130_market_v1"
$env:PRICE_ACCEPTANCE_RUN_DIR      = "$ml\data\raw\kamis_runs\history_20221130_20261129"
.\mvnw.cmd -B spring-boot:test-run "-Dspring-boot.run.main-class=com.agrihungry.price.acceptance.PriceDemoServer"
# 끝낸 뒤
Remove-Item Env:PRICE_ACCEPTANCE_SNAPSHOT_DIR, Env:PRICE_ACCEPTANCE_RUN_DIR

# 창 2: FE 저장소 루트. 합성 모드는 끈다(켜져 있으면 KAMIS 응답을 거부한다).
$env:VITE_USE_MOCK='false'; $env:VITE_PRICE_API='live'
$env:AGRIHUNGRY_DEV_API_PROXY_TARGET='http://127.0.0.1:18080'
$env:AGRIHUNGRY_DEV_SYNTHETIC_PRICE='false'
npm.cmd run dev -- --strictPort
```

FE 창은 끝낸 뒤 `Remove-Item Env:VITE_USE_MOCK, Env:VITE_PRICE_API, Env:AGRIHUNGRY_DEV_API_PROXY_TARGET, Env:AGRIHUNGRY_DEV_SYNTHETIC_PRICE`.

### 포트를 바꿀 때

- BE 포트는 `PRICE_DEMO_PORT`. FE의 `AGRIHUNGRY_DEV_API_PROXY_TARGET`도 같은 포트로 맞춘다.
- FE를 5173이 아닌 포트로 열면 BE를 띄우기 **전에** 창 1에 `$env:APP_CORS_ALLOWED_ORIGINS='http://localhost:<FE 포트>'`를 두고, FE는 `npm.cmd run dev -- --port <FE 포트> --strictPort`로 띄운다. 이 서버는 `test` 프로필이라 `src/test/resources/application-test.yml`의 허용 Origin이 쓰이며 **`CORS_ALLOWED_ORIGINS`는 효과가 없다.** 지정한 값은 목록 전체를 대신하므로 그 실행에서 5173은 거부된다. 끝낸 뒤 `Remove-Item Env:APP_CORS_ALLOWED_ORIGINS`.
- 허용되지 않은 Origin(403)이나 BE 기동 전 접속(502) 뒤에는 FE의 "로그인 상태를 확인하지 못했습니다" 안내가 원인을 고쳐도 남을 수 있다. 복구 방법은 FE 안내 문서의 같은 제목 절에 있다.

### 종료와 한계

- 종료는 `Ctrl+C`. 컨테이너는 Spring 종료 때 없어지고, 강제 종료해도 Testcontainers Ryuk가 정리한다. 남았는지 확인: `docker ps -a --filter label=com.agrihungry.price-demo.run`.
- FE `dev` `eb5ded5`의 live 모드는 `source=KAMIS`만 받아 합성 서버의 I-2·I-3이 오류가 된다. 합성 자료의 `spring-boot:test-run` 기동과 FE PR #33 화면 확인은 다른 세션이 했다(9장).
- 실제 표본으로 서버를 띄우거나 FE를 붙이는 것은 **아직 실행해 보지 않았다.** `KAMIS` 선언 응답이 FE 최소 계약의 값 조건을 만족한다는 것은 `dev` `eb5ded5` 코드를 읽은 판단이다. 또 FE live 안내 문구는 수집 시각이 함께 표시된다고 말하지만 `collectedAt`은 `null`이다.

## 7. 실제 소매가 통합 시연에 아직 필요한 것 (2026-12-04)

| 필요한 것 | 현재 | 담당·근거 |
| --- | --- | --- |
| KAMIS 이용·재배포·출처 표시 조건 확인 | **미확인**. 이것 없이는 외부에 보이는 시연·공개 적재 불가 | 1장 |
| 공통 `price_item` ID 값, BE 버전 관리 초기 제공 목록(지역 × 품목) | 방향만 결정. 값·목록·읽기 구현 없음. ML `scrum44-selection-policy.md`는 잠정이며 숫자 ID를 정하지 않는다 | SCRUM-44/69 |
| 서비스 적재 경로(ML → BE 가격 테이블)와 쓰기 계정, 대표값 규칙 버전 | 없음. ML `price-db-adapter-mapping.md`는 매핑 문서뿐. 여기 적재 코드는 테스트 전용 | ML, `docs/db/price.md` |
| `collectedAt` 근거 저장 | 저장 위치 없음 → `null` | B1 |
| 운영 활성화 변경 | `prod`에서 켜면 기동 거부(그대로 둠) | `price-read-api.md` 0.1 |
| API 서버·HTTPS 환경과 FE `VITE_PRICE_API=live` 배포 | 이 작업에서 환경에 접속·확인하지 않음 | SCRUM-76/77 |
| 게시글 품목과 가격 품목 ID 정합 | 미이전(B2). FE 가격 화면의 관련 글은 품목이 맞는다는 보장이 없다 | SCRUM-41 |
| 최신 가격 | 고정 표본 이후는 새 수집 승인 필요(이 작업은 KAMIS 호출 0) | 팀 |

## 8. 2026-12-04 이 브랜치에서 실행한 것 (Windows, 로컬 Docker, 합성 데이터)

명령: `./mvnw -B test "-Dtest=com.agrihungry.price.**.*Test" "-DargLine=-Xmx700m -Dspring.test.context.cache.maxSize=1"`.
**실행은 끝나지 않았다.** 호스트 메모리 부족으로 작업 도구가 중지했고 Maven의 `BUILD` 결과가 없다.

| 구분 | 결과 |
| --- | --- |
| 중지 전에 끝난 12개 클래스 | 97건: 96건 통과, 실패·오류 0, skipped 1(`RealSamplePriceAcceptanceIntegrationTest`, 표본 경로 미지정) |
| 그중 Docker 통합 | `PriceApiIntegrationTest` 16, `PriceApiDefaultOffIntegrationTest` 1, `SyntheticPriceAcceptanceIntegrationTest` 1, `PriceDemoServerIntegrationTest` 1 통과 |
| 그중 비Docker | `PriceReadApiGateTest` 25, `PriceRequestParserTest` 19, `PriceDisplayTest` 14, `PriceControllerWebMvcTest` 7, `PriceReadApiDisabledWebMvcTest` 2, `FrozenRetailSampleTest` 5, `PriceDemoServerDataTest` 5 통과 |
| 중지 뒤 따로 실행한 비Docker 2개 클래스(조정자 지시, 한 클래스씩 `-DargLine=-Xmx384m`) | `PriceQueryServiceTest`(이 브랜치가 수정) 11건, `ConfiguredRegionItemAvailabilityTest` 5건 통과. 두 실행 모두 `BUILD SUCCESS` |
| **미완료** | `PriceSchemaTest`(중지 시점에 컨테이너 기동 중, 다시 실행하지 않음. 이 브랜치는 스키마를 바꾸지 않았다) |
| **실행하지 않음** | 전체 `./mvnw verify`, 실제 고정 표본(인수 테스트·시연 서버 모두), `spring-boot:test-run` 명령, FE 계약·화면 연동, GitHub CI(푸시하지 않음) |

합치면 가격 테스트 14개 클래스에서 112건 통과, skipped 1이다. 하나의 `BUILD SUCCESS`로 확인한 결과는 아니다.

중지 뒤 남아 있던 이 실행의 Maven·surefire 프로세스를 종료했고 Testcontainers 컨테이너가 정리되는 것을 확인했다. 실행 전에 있던 컨테이너는 건드리지 않았다.

## 9. FE 초안 PR #33과의 대조 (2026-12-04)

FE `feat/SCRUM-77-fe-local-demo` `b004bd3`의 `docs/synthetic-price-local-demo.md`·개발 서버 설정 코드를 6장·시연 서버 배너와 대조해 고쳤다.

| 어긋난 것 | 고친 것 |
| --- | --- |
| 6장의 FE 명령에 `AGRIHUNGRY_DEV_SYNTHETIC_PRICE=true`가 없고, 합성·실제 표본이 같은 명령을 씀 | 6장을 두 모드로 나눔. 배너가 자료 종류에 맞는 값(`true`/`false`)을 출력 |
| 합성 서버 배너가 "FE에서 오류가 난다"고만 안내 | FE PR #33의 합성 모드가 필요하고 일반 live는 거부한다고 안내 |
| FE 대체 포트의 CORS 설정 안내 없음 | 6장과 배너에 `APP_CORS_ALLOWED_ORIGINS` 추가. `CORS_ALLOWED_ORIGINS`는 이 서버에 효과 없음 |

**다른 세션의 확인(FE 안내 문서의 "확인 기록"을 옮긴 것. 이 작업에서 다시 실행하지 않음).** 대상 BE는 이 브랜치의 `c8d9fa0`: 합성 자료의 `spring-boot:test-run` 기동, FE PR #33 합성 모드의 가격 화면·합성 표시, 합성 설정을 뺀 FE의 합성 응답 거절, FE 5277 포트에서 `CORS_ALLOWED_ORIGINS` 미적용·`APP_CORS_ALLOWED_ORIGINS` 적용. 실제 표본, 모바일 폭, 로그인·게시글 작성 흐름은 확인하지 않았다. 이번에 바꾼 배너와 6장의 명령으로는 FE를 다시 붙여 보지 않았다.

**이 수정에서 실행한 것 (Windows, 로컬 Docker, 합성 데이터).**

| 실행 | 결과 |
| --- | --- |
| `spotless:check` + `PriceDemoServerDataTest`(배너 2건 추가, 7건)·`FrozenRetailSampleTest`(5건) | 12건 통과, 실패·skip 0 |
| 커밋하지 않은 임시 테스트로 `PriceDemoServer.main` 실행 (`PRICE_DEMO_PORT=0`, `APP_CORS_ALLOWED_ORIGINS=http://localhost:5277`, `CORS_ALLOWED_ORIGINS=http://localhost:5999`) | 1차: MySQL 컨테이너가 3회 모두 Testcontainers 대기 시간 안에 접속되지 않아 실패. 2차: MySQL 시작이 한 번 실패한 뒤 기동. 배너가 `SYNTHETIC`·`AGRIHUNGRY_DEV_SYNTHETIC_PRICE=true`를 출력했고 허용 Origin은 `APP_` 값(5277)이었음. 두 실행 뒤 시연 라벨 컨테이너 없음 |

**실행하지 않은 것:** 6장의 PowerShell 명령 그대로의 실행, FE 연동(HTTP Origin 요청 포함), 실제 고정 표본, `PriceDemoServerIntegrationTest` 등 다른 테스트, 전체 `./mvnw verify`, GitHub CI(푸시하지 않음).
