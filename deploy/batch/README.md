# 일일 가격 배치

운영 서버에서 하루 한 번 도는 스크립트 두 개다. 저장소 사본은 서버 설치본과 메일 주소 두 줄만 다르다(주소는 `batch.conf`에 둔다).

## 순서

cron 한 줄([`crontab.example`](crontab.example))이 UTC 01:00(KST 10:00)에 아래 순서로 실행한다. 실측 배치가 실패해도 예측 배치는 실행한다(있는 이력까지만 쓴다).

1. `daily-price-batch.sh`(실측): KAMIS 수집(ML 이미지) → DB 백업(직후에 최근 7개만 남긴다. 깨진 백업 파일은 지운다. 적재가 실패해도 쌓이지 않는다) → 적재(BE 일회성 컨테이너) → 보존 기간이 지난 파일 정리. 적재된 마지막 날짜 다음 날부터 어제까지 받는다. 31일을 넘는 공백이나 가격 데이터가 없는 DB(초기 적재)는 처리하지 않고 실패한다.
2. `daily-forecast-batch.sh`(예측): 운영 DB에서 소매 이력 내보내기 → ML `service-forecast` → BE 예측 적재 → 정리.

실패하면 실행 로그에 남기고 메일을 보낸다. 서비스 중인 app·mysql·redis 컨테이너는 다시 만들지 않는다.

ML 이미지는 `batch.conf`의 `ML_IMAGE`에 태그로 고정한다. 예측 모델은 `--model`로 항상 명시하며 값은 `FORECAST_MODEL`(기본 `lgbm-price-v1`)이다.

## 설치 위치와 권한

- 스크립트와 `batch.conf`: `$HOME/agrihungry-batch/`. 스크립트 권한은 `0700`.
- 저장소 체크아웃: `$HOME/agrihungry-be/`(스크립트가 그 아래 `deploy/`를 쓴다).
- 작업 폴더: `/srv/agrihungry-price-load/`의 `daily/`, `reports/`, `forecast/in/`, `forecast/out/`. 컨테이너 사용자(uid 10001)가 쓰는 폴더다.
- 실행 계정은 `docker`를 쓰고 `sudo`를 실행할 수 있어야 한다(cron이므로 암호 입력 없이). 호스트에 `python3`, `flock`이 있어야 한다.

## 스크립트가 기대하는 파일

| 파일 | 역할 |
|---|---|
| `$HOME/agrihungry-batch/batch.conf` | `ML_IMAGE`, `MAIL_TO`, `MAIL_FROM`, 선택 `FORECAST_MODEL`. [`batch.conf.example`](batch.conf.example) |
| `$HOME/.config/agrihungry/kamis.env` | KAMIS 인증(`KAMIS_CERT_KEY`, `KAMIS_CERT_ID`). 권한이 `0600`이 아니면 실측 배치가 실패한다 |
| `$HOME/.config/agrihungry/resend-smtp-key` | 실패 메일 발송 키(`0600`) |
| `$HOME/agrihungry-be/deploy/compose.price-load-once.yaml` | 실측 적재 일회성 컨테이너 |
| `$HOME/agrihungry-be/deploy/compose.price-forecast-load-once.yaml` | 예측 적재 일회성 컨테이너 |

compose 파일은 [`../dc.sh`](../dc.sh)로 실행하므로 배포 폴더의 `prod.env` 등도 있어야 한다.

## 중복 실행 잠금

두 스크립트는 같은 잠금 파일 `$HOME/agrihungry-batch/daily-price.lock`을 쓴다. 실측 배치는 잠금이 잡혀 있으면 바로 실패하고, 예측 배치는 30분(1800초)까지 기다린 뒤 실패한다.

## 수동 실행

```bash
cd "$HOME/agrihungry-batch"
./daily-price-batch.sh --no-mail
./daily-forecast-batch.sh --no-mail
FORECAST_OUT_NAME=<이름> ./daily-forecast-batch.sh --no-mail --no-load
```

- `--no-mail`: 실패해도 메일을 보내지 않는다.
- 두 스크립트 모두 모르는 인자는 `unknown argument`로 거부하고 종료 코드 2로 끝낸다(실행 로그·메일 없음).
- `--no-load`: 예측 배치만. 산출물을 만들고 적재하지 않는다. `FORECAST_OUT_NAME`(산출물 폴더 이름, 기본 `yyyymmdd`)과 반드시 함께 쓴다.
- `BATCH_START=YYYY-MM-DD`: 실측 배치의 시작일을 바꾸는 점검용 환경 변수. 이미 있는 날짜의 값이 같으면 바뀌지 않고, 다르면 입력 전체가 거부된다.

## 같은 날 다시 실행

- 실측: 어제까지 적재돼 있으면 `UP_TO_DATE`로 끝난다. 앞선 실행이 적재 전에 실패했으면 같은 구간을 다시 받는다.
- 예측: 그날 산출물이 완성돼 있으면 다시 만들지 않고 그것을 다시 적재한다(BE는 무변경 성공). `FORECAST_MODEL`을 바꿔도 마찬가지다. 완성되지 않은 산출물 폴더는 지우고 다시 만든다.

## 로그

`$HOME/agrihungry-batch/logs/`에 쌓인다. 로그와 메일에는 가격 값을 남기지 않는다.

- `daily-price.log`, `daily-forecast.log`: 실행 결과 한 줄(JSON)
- `collect-stderr.log`, `load-output.log`, `forecast-stderr.log`, `forecast-load-output.log`: 컨테이너 출력. 1MB를 넘으면 정리 단계에서 끝 2000줄만 남긴다
- `cron.log`: cron이 실행한 두 스크립트의 표준 출력·오류
