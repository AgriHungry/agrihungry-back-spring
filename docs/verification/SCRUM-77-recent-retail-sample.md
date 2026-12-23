# SCRUM-77 최근 소매 표본(2026-11-28~12-03)의 격리 검증

> 후속 결과 (2026-12-23 기준): 이 문서의 6장 "미정·없음" 항목(공통 `price_item` ID·제공 목록, 서비스 적재 경로·`calc_rule_version`, I-4 없음, `prod` 기동 거부)은 2026-12-04 시점이다. 이후 제공 목록은 14지역×12품목 중 166조합(`service-actual-v3`, 2026-12-11 승인)으로 정해졌고, 서비스 적재 경로(SCRUM-72)와 규칙 이름 `REGION_MEDIAN_V1`이 정해져(`REGION_MEDIAN_V1_PROVISIONAL`은 실험용 이름) 가격 조회 API가 운영에서 활성화됐으며 I-4 예측도 제공된다(SCRUM-122). `collectedAt`은 계속 `null`이고 KAMIS 이용·재배포 조건은 여전히 미확인이다([README 15장](../../README.md#알려진-한계-및-후속-과제)). [가격 조회 API](../price/price-read-api.md) · [SCRUM-72](SCRUM-72-be-batch-load.md)

- 작성 2026-12-04. 기준: BE `dev` `7f2bba7`, 브랜치 `feat/SCRUM-77-recent-retail`. ML 수집·고정 코드는 agrihungry-ml `feat/SCRUM-70-year-artifact` `fc82faf`(작업 트리 변경 없음).
- **범위: 사용자가 승인한 추가 KAMIS 수집 결과를 읽기 전용으로 검증하고, 일회용 DB·로컬 서버·합성 계정으로 가격 API와 FE 연결을 확인한 것.**
  운영 배포·운영 DB·실서버 시연이 아니며 SCRUM-77·SCRUM-41 완료 근거가 아니다.
- 이 작업의 KAMIS 호출 0. 수집은 별도 ML 작업이 했다. 가격 값·표본 파일은 이 저장소·CI·외부에 올리지 않았다(이 문서에는 해시·행 수·코드·날짜만 있다).
- 기존 고정 표본 절차는 `SCRUM-77-frozen-retail-price-acceptance.md`. 이 문서는 그 도구에 두 번째 실제 표본을 고정한 것과 그 실행 기록이다.

## 1. 표본 위치와 이용 조건

| 항목 | 내용 |
| --- | --- |
| 원본 run | ML worktree의 git 무시 경로 `data/raw/kamis_runs/scrum77-20261204/`(`run.json`·`catalog.json`·`checkpoint.json`·`raw/` 요청 manifest 20 + 인증값 치환 응답 20) |
| 정규화·품질 | 같은 worktree `data/processed/kamis_runs/scrum77-20261204/`(rows·observations·quarantine CSV, `sample_metadata.json`), `reports/kamis_runs/scrum77-20261204/` |
| 고정 MARKET 표본 | 이 작업이 ML `kamis-freeze-market`을 오프라인으로 돌려 **작업자 임시 폴더**에 만든 `scrum77_20261204_market_v1/`(ML 저장소에 쓰지 않음). 재현은 3장 |
| **이용·재배포 조건** | **확인되지 않음**(기존 표본과 같음). 화면 공유·녹화·발표·배포·외부 게시에 쓰지 않는다 |
| **최종 서비스 ID·제공 목록** | **정해지지 않음.** 카탈로그는 `scrum39-provisional-sample-v1`(잠정 표본). 여기의 `itemId` 1~4와 5×4 허용 목록은 일회용 DB에서만 뜻이 있다. ML `scrum44-selection-policy.md`(잠정)는 양파 지원·사과 조건부·배추·무 보류(예측 기준)이며 숫자 ID를 정하지 않는다 |

## 2. 검증한 것 (읽기 전용)

| 주장 | 근거 |
| --- | --- |
| 요청 20건 완료 | `checkpoint.json` 20개 모두 `DONE_000`, 시도 1회·일시 실패 0. 요청 manifest 20개 모두 `action=periodRetailProductList`, HTTP 200, 원천 코드 `000`(`SOURCE_000`), `p_convert_kg_yn=N`, 요청 기간 2026-11-28~2026-12-03, `run.json` 계획(20건)과 파라미터 일치, 응답 파일 SHA-256이 manifest·checkpoint 기록과 같음 |
| 인증값 미노출 | run·manifest·응답의 인증 필드가 모두 `<REDACTED>`(비치환 값 0건). 이 작업은 인증값·환경 파일을 읽지 않았다 |
| 수집 시각 | 요청 시각 2026-12-04 13:30:29~13:31:07 KST(checkpoint `collected_at`). **BE에 저장 위치가 없어 적재하지 않았고 API `collectedAt`은 `null`** |
| 소매(RETAIL)·단위 | run·표본 manifest의 원천 `KAMIS`·`periodRetailProductList`·`RETAIL`·`KRW`. 단위는 응답 `kindname` 괄호와 카탈로그가 일치: 배추 가을 상품 `1포기`, 무 가을 상품 `1개`, 양파 상품 `1kg`, 사과 후지 상품 `10개`(코드 200/211/03/04, 200/231/03/04, 200/245/00/04, 400/411/05/04) |
| 지역 | 3211 춘천, 3214 강릉, 3311 청주, 3511 전주, 3711 포항(응답 `countyname` 일치). 카탈로그 파일 SHA-256 `fad458df…34b5`는 기존 표본 run의 카탈로그와 같음 |
| 날짜 | 요청 기간 6일 중 원천 행은 **2026-11-30~12-03의 4일**뿐(11-28·29는 토·일, 응답에 행 없음). 20개 지역×품목 모두 4일. 행이 없는 날은 채우지 않는다(D19) |
| 행 수 | 원천 행 288 = 평균 80 + 평년 80 + MARKET 128. 격리(quarantine) 0, 범위 밖 0 |
| 누락(`-`) | MARKET 3행: 포항 E-유통 사과 1일, 청주 B-유통 무 2일. 같은 날 같은 지역의 다른 시장 값이 있어 지역 대표값의 `MISSING`은 0, `TRADED` 80 |
| 시장 코드 | 공식표 일치 112행, 코드 없는 강릉 `C-유통` 16행은 `UNKNOWN`·`market_code NULL` 그대로 |
| 고정 표본 | ML `kamis-freeze-market`이 원본 20개 해시와 run 식별자를 검증하고 정규화를 다시 만들어 디스크 CSV·`sample_metadata.json`의 체크섬과 대조한 뒤 생성(`CREATED`). 생성 전후 ML worktree `git status` 변화 없음 |

## 3. 고정값(`Pins.SCRUM77_20261204`)과 재현

| 파일·값 | SHA-256·수 |
| --- | --- |
| `manifest.json` | `43f315fc73c83ea5ae89a670e5d47869e53fb4ab9f4f336af601cd9a118403d0` |
| `market_rows.csv` | `ed49f394e8f7af449a074cedc0ed242467fad6698c26219064a48e67d2af755e` (128행, `-` 3) |
| `market_observations.csv` | `8c3ed79b24dd5ae9cc599fe579bf0e73f5f0ec683c19723379291f2a58997c91` (125) |
| 지역 대표값 대조 | `4c774bb9…b075` (TRADED 80, MISSING 0) |
| I-2·I-3 응답 대조(조회 기간 2026-11-28~12-03) | `f14c0eab…18f3` (125줄) |

- 대표값·응답 대조 해시는 BE 코드가 아니라 ML `region_daily.py` 집계 + HALF_UP 표시·D33 비교를 계산하는 별도 Python 스크립트(커밋하지 않음)로 구했다. **같은 스크립트가 기존 표본에서 `Pins.SCRUM39`의 두 해시(`f5efb7c2…`, `6c4d63e3…`)를 그대로 재현**하는 것을 먼저 확인했다.
- 해시를 맞추려고 바꾼 값은 없다. 기존 `Pins.SCRUM39`는 그대로이고, 실제 표본은 `Pins.REAL_SAMPLES` 중 `manifest.json` 해시가 같은 것만 고른다(없으면 `SHA256_MISMATCH:manifest.json`). 고른 뒤 나머지 파일·run 파일·원본 응답 20개·행 대조를 모두 다시 한다.
- `manifest.json`은 표본 폴더 이름과 생성한 ML 커밋을 담는다. 같은 바이트를 얻으려면 ML `fc82faf`(깨끗한 트리)에서 폴더 이름을 그대로 쓴다.

```powershell
# ML 저장소 루트(읽기 전용 입력). 출력은 저장소 밖의 임시 폴더.
$out = "$env:TEMP\agrihungry-frozen\scrum77_20261204_market_v1"
uv run agrihungry-ml kamis-freeze-market --run-dir data/raw/kamis_runs/scrum77-20261204 --out $out

# BE 저장소 루트
$env:PRICE_ACCEPTANCE_SNAPSHOT_DIR = $out
$env:PRICE_ACCEPTANCE_RUN_DIR      = '<ML 경로>\data\raw\kamis_runs\scrum77-20261204'
.\mvnw.cmd -B test "-Dtest=RealSamplePriceAcceptanceIntegrationTest"
Remove-Item Env:PRICE_ACCEPTANCE_SNAPSHOT_DIR, Env:PRICE_ACCEPTANCE_RUN_DIR
```

시연 서버(`PriceDemoServer`)도 같은 두 변수로 이 표본을 받는다(기존 문서 6장의 "실제 고정 표본" 절차, 경로만 바꿈).

## 4. MySQL 기동 대기 (테스트 설정 변경)

이 PC의 Docker에서 `mysql:8.4` 첫 기동(초기화 → 임시 서버 → 본 서버)은 약 2분(측정 1분 57초)이 걸려 Testcontainers JDBC 접속 대기 기본값 120초와 경합했다. 실제 표본 인수 테스트가 세 번 모두 `Container is started, but cannot be accessed`로 실패했다. `TestcontainersConfiguration`과 `PriceDemoServer`의 MySQL에 `withStartupTimeoutSeconds(300)`을 두었다(준비되면 바로 진행하므로 빠른 환경·CI 시간에는 영향 없음). `withStartupTimeout(Duration)`은 이 대기를 바꾸지 않아 효과가 없음을 실행으로 확인했다.

## 5. 이 작업에서 실행한 것 (Windows, 로컬 Docker)

| 실행 | 결과 |
| --- | --- |
| `FrozenRetailSampleTest`(고정값 선택 1건 추가, 6건)·`PriceDemoServerDataTest`(7건), `-Xmx512m` | 13건 통과, `BUILD SUCCESS` |
| `RealSamplePriceAcceptanceIntegrationTest`, **최근 표본** | 기동 대기 변경 전 2회: MySQL 접속 대기 120초 초과로 오류(4장). 변경 뒤 **통과**(Tests run 1, 실패·오류·skip 0, 494초). 적재 대표값·I-0~I-3 응답이 3장 기대값과 같음 |
| 같은 테스트, **기존 표본 `scrum39_20261130_market_v1`**(회귀) | **통과**(Tests run 1, 실패·오류·skip 0, 5,077초. 느린 디스크에서 행 단위 적재가 대부분) |
| `PriceDemoServer`(`spring-boot:test-run`, `PRICE_DEMO_PORT=18177`, `APP_CORS_ALLOWED_ORIGINS=http://localhost:5377`), 최근 표본 | 기동. 배너 `source=KAMIS`, 조사일 2026-11-30..12-03, 5개 지역·4개 품목, 이용 조건 미확인 경고. `127.0.0.1:18177`에서만 수신 |
| HTTP로 I-0~I-3 | I-0 지역 5, I-1(3311) 품목 4(단위 `1포기`·`1개`·`1kg`·`10개`), I-2 `source=KAMIS`·`RETAIL`·`KRW`·`collectedAt=null`·`baseDate=2026-12-03`·4품목 TRADED·비교일 12-02, I-3 날짜 12-03·12-02·12-01·11-30(11-28·29 행 없음). 허용 목록 밖 지역 404, 없는 품목 404 |
| 합성 계정(일회용 DB, `example.test`) | 가입 201, 로그인 200, `GET /members/me` 200, 토큰을 붙인 I-2 200. 품목 없는 게시글 작성 201·삭제 204. **가격 `itemId`를 단 게시글은 404 `ITEM_NOT_FOUND`**(게시글 품목과 가격 품목 미정합, B2) |
| FE `dev` `1191f75`(저장소 밖 임시 폴더로 내보내 `npm ci`), 일반 live 모드(`AGRIHUNGRY_DEV_SYNTHETIC_PRICE=false`), `--port 5377 --strictPort` | Orca 브라우저에서 합성 계정 로그인 → 홈 이동, `/prices?region=3711&item=4`: I-0~I-3·관련 글 요청 모두 200, 출처 줄 "출처: KAMIS 일별 소매가격 · 단위: 원(KRW) · 수집 시각 정보 없음", 기준일 2026.12.03, 비교 "vs 2026.12.02". 계약 오류 없음. 예측(I-4) 404 → "예측 정보를 확인하지 못했습니다"(이 BE에 I-4 없음). 관련 글 "아직 글이 없습니다" |
| 정리 | 브라우저 탭 닫음, FE·BE 프로세스 종료, 시연·테스트·진단 컨테이너 0개 확인. 다른 세션의 컨테이너·프로세스는 건드리지 않음 |

화면 값·응답 가격은 이 문서와 보고에 옮기지 않았다(이용 조건 미확인). 화면 녹화·스크린샷 공유는 하지 않았다.

**실행하지 않은 것:** 전체 `./mvnw verify`, 다른 가격 통합 테스트, GitHub CI(푸시하지 않음), 모바일 폭, 회원가입 화면을 거친 가입(가입은 API로 함), 운영·HTTPS 통합 환경. 이 결과는 **로컬 격리 리허설**이며 실제 소매가 통합 시연 완료가 아니다.

**B2 후속(SCRUM-41, 이 리허설 이후):** 위 404의 해결 경로로 `app.community.item-source=price-catalog`(환경 변수 `APP_COMMUNITY_ITEMSOURCE`, `app.community.items`는 비움, 가격 조회 API 켜짐, `local`·`test` 전용)를 추가했다. 규칙은 `docs/price/price-read-api.md` 7장(**잠정**). 합성 데이터의 `PostPriceCatalogIntegrationTest`로만 확인했다. **미검증:** 이 최근 표본·`PriceDemoServer`·FE 화면에서 이 설정으로 게시글 작성과 관련 글 표시, 환경 변수 방식의 지정, 기존 게시글이 있는 DB의 전환, `prod`. 기본값은 `config`라 위 표의 결과는 설정을 바꾸지 않으면 그대로다. 최종 공통 품목 ID·제공 목록은 SCRUM-44/69에서 **정해지지 않았다**.

## 6. 아직 아닌 것

| 항목 | 상태 |
| --- | --- |
| KAMIS 이용·재배포·출처 표시 조건 | **미확인.** 외부에 보이는 시연·공개 적재 불가 |
| 공통 `price_item` ID·BE 버전 관리 제공 목록(SCRUM-44/69) | **미정.** 여기의 ID·허용 목록은 일회용 |
| 서비스 적재 경로·쓰기 계정·`calc_rule_version` | 없음. 적재는 테스트 코드(`FrozenRetailSeeder`)뿐, 규칙명 `REGION_MEDIAN_V1_PROVISIONAL`은 실험용 |
| `collectedAt` | 근거(checkpoint 수집 시각)는 있으나 BE 저장 위치가 없어 `null`(B1) |
| 운영 활성화·운영 DB·HTTPS 통합 환경 | 접속·변경하지 않음. `prod`에서는 여전히 기동 거부 |
| 최신성 | 마지막 원천 날짜 2026-12-03. "현재 가격"으로 설명하지 않는다 |
| 품목 범위 | 4개 품목의 한 품종·등급(배추·무 `가을`, 사과 `후지`)의 계절 구간 |
