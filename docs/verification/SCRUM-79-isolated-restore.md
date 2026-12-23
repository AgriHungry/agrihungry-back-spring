# SCRUM-79 격리 복원 점검

> 후속 결과 (2026-12-23 기준): 이 점검(`restore-check`)은 이후 PR CI에서 실행됐다. 첫 실행은 2026-12-03 01:22(KST)에 성공했고([run 46924855239](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46924855239)), 2026-12-22 dev→main PR #134의 head `ae4fe33`에서도 성공했다([run 50942014240](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/50942014240)). 스크립트와 시드는 이후 마이그레이션에 맞춰 갱신됐고(`b164cc4`, `e38343c`), 아래 "19개 테이블"은 작성 시점 값이며 현재 애플리케이션 테이블은 34개다. 이 점검은 합성 데이터의 격리 복원이며 운영 EC2 실데이터 복원 훈련은 아직 남은 과제다([README 15장](../../README.md#15-회고-및-개선-방향)).

- 기준: `bd69524`, 브랜치 `ci/SCRUM-79-isolated-recovery`, 작성 2026-12-03
- 근거: [BE 운영·복구 검토](SCRUM-79-be-operations-recovery.md) §8·§9, [배포 준비 가이드](../deployment/SCRUM-52-deployment-preparation.md) §6·§11. 두 문서와 PR #28의 파일은 바꾸지 않았다. 저장소에 `AGENTS.md`는 없다.
- **상태: 작성과 로컬 정적 검사까지다. GitHub Actions에서 아직 한 번도 실행하지 않았으므로 복원이 성공한다는 증거는 없다.**

## 1. 추가한 파일

| 파일 | 내용 |
| --- | --- |
| `.github/workflows/restore-check.yml` | PR(`main`·`dev`, 배포·점검 파일 변경 시)과 수동 실행. 필수 체크 아님, Secrets 미사용, 덤프 업로드 없음 |
| `scripts/ci/restore-check.sh` | GitHub-hosted 러너가 아니면 시작하지 않는다. `deploy-stack-check.sh`의 함수를 `source`해 재사용 |
| `scripts/ci/restore-check-seed.sql` | 마이그레이션의 19개 테이블 전부에 넣는 합성 행 |

`paths`에 `src/main/resources/db/migration/**`은 넣지 않았다. 스키마만 바꾼 PR에서는 이 점검이 돌지 않는다.

## 2. 점검이 확인하도록 만든 것 (실행 전)

| 단계 | 확인 |
| --- | --- |
| source | 합성 원본 스택에서 앱의 Flyway가 스키마 생성 → 앱 정지 → 합성 데이터 적재. 빈 테이블은 UNKNOWN |
| backup | `backup`@`localhost` 권한이 `agrihungry.*`의 `SELECT, SHOW VIEW, TRIGGER`뿐, 쓰기·DDL·`mysql.user`·계정 생성·TCP 접속 거부. 가이드의 `mysqldump` 옵션으로 백업, `pipefail`·완료 표시·계정 문장 부재 확인. 백업 뒤 원본에만 표식 행 추가 |
| restore | 원본 컨테이너 정지 → 새 비밀·새 프로젝트 생성. 적재 전에 `server_uuid`·컨테이너·볼륨이 원본과 다름, DB 테이블 0개, Redis 키 0개가 아니면 중단 |
| verify | `SHOW CREATE TABLE`, 테이블별 행 수·내용 해시, `flyway_schema_history` 전체 열이 원본과 일치. 저장소 마이그레이션 버전과 일치. 표식 행 부재. 한글·이모지·이스케이프 문자·이진 값·DECIMAL·생성 컬럼 값. 정리 작업자를 끈 복원본으로 앱 기동(`validate`)·API 조회, 기동 뒤 데이터 불변. UNIQUE·CHECK·FK 거부 |
| cleanup | 이 실행의 `-src`·`-dst` compose 프로젝트만 삭제하고 잔여 0개 확인. 프로젝트 밖 대조 볼륨이 남는지 확인한 뒤 삭제 |

## 3. 권한 제한 백업 계정 검토

합성 환경에서는 실제 비밀 없이 검증할 수 있는 구조다(실행 결과는 아직 없음).

- 비밀은 실행마다 생성해 `::add-mask::` 처리하고 파일로만 둔다. 백업·root 비밀번호는 컨테이너 안에서 읽어 러너 명령행에 나오지 않는다.
- 덤프는 러너 임시 디렉터리(700, 파일 600)에만 있고 내용은 출력하지 않는다. 비교 출력은 DDL·행 수·해시·Flyway 이력이다. 점검 SQL이 실패하면 합성 값이 로그에 보일 수 있고, 실패 시 진단 단계가 마스킹된 컨테이너 로그 끝부분을 출력한다.
- 백업 계정으로 되지 않는 것: 계정 생성과 복원은 root가 필요하다. 컨테이너 root와 호스트 docker 권한자는 백업 비밀 파일을 읽을 수 있으므로 권한 제한은 그들을 막지 못한다.

가이드 §6 명령에서 발견한 것(가이드는 담당자 몫이라 고치지 않았다):

| 항목 | 결과 | 제안 |
| --- | --- | --- |
| 백업 명령 `mysqldump … \| gzip` | `pipefail`이 없으면 `mysqldump`가 실패해도 종료 코드 0이고 유효한 gzip이 남는다(셸에서 `false \| gzip`으로 확인) | `set -o pipefail`과 마지막 줄 `-- Dump completed` 확인 |
| 백업 계정 생성의 `sed "s/@PW@/…/"` | 정적 읽기: 비밀번호가 컨테이너 안 `sed` 프로세스 인자에 잠깐 보인다 | 이 점검처럼 heredoc으로 mysql 표준 입력에 전달 |
| 복원 명령 | 대상이 비어 있는지·원본이 아닌지 확인하는 단계가 없다 | 적재 전 테이블 수·대상 식별 확인 |

## 4. 이전 버전 배포: 격리 검증안 (구현하지 않음)

범위가 분명한 대상은 직전 `dev` 병합 `f55bc9d`(PR #28) 하나다.

- 정적 확인: `f55bc9d..bd69524`는 마이그레이션·`src/main/resources`·`pom.xml`·`Dockerfile`·`deploy/`가 같다. 그 전 `a8fb6a6`에는 `Dockerfile`이 없다. `V202612021000` 이전 코드로의 롤백은 스키마가 달라 이 안의 범위가 아니다.
- 차이는 인증 코드(비밀번호 변경 M-5)다. MySQL은 기존 `password_hash`·`auth_version` 컬럼을 쓰고, 정적 diff에서 Redis 세션 필드 추가는 보이지 않았으며 요청 제한 키가 새로 생겼다. 동작 호환성은 실행해 확인해야 한다.
- 안: 같은 일회용 러너에서 `f55bc9d` 이미지를 따로 빌드 → 현재 버전으로 합성 회원 가입·로그인·비밀번호 변경 → 같은 DB·Redis에서 `APP_IMAGE`만 이전 이미지로 교체 → 기동(`validate`), Flyway 이력 불변, 예제 API, 새 비밀번호 로그인 성공·옛 비밀번호 거부, 기존 세션 재발급 확인. 이전 버전에는 M-5 API가 없다.
- 통과해도 이 두 커밋 사이의 합성 호환성일 뿐이며 레지스트리 이미지 보관, 실제 서버 교체 절차, 중단 시간은 증명하지 않는다.

## 5. 로컬 검증

Docker 데몬·MySQL·Redis·서버에 접속하지 않았고 점검 스크립트를 실행하지 않았다.

| 검사 | 결과 |
| --- | --- |
| `bash -n` | 통과 |
| `shellcheck -x scripts/ci/restore-check.sh` (LF 사본) | 통과(사유를 적은 SC2016·SC2034 제외). 작업 트리의 기존 파일은 `core.autocrlf=true`로 CRLF라 LF 사본에서 검사했다 |
| `actionlint` (새 워크플로) | 통과 |
| 시드 INSERT와 마이그레이션의 정적 대조(임시 스크립트) | 19/19 테이블, 컬럼 이름·필수 컬럼·값 개수 일치. SQL 의미·제약 만족은 확인하지 못함 |

## 6. 아직 확인하지 못한 조건

첫 CI 실행에서 확인해야 한다.

- 백업 계정 권한만으로 MySQL 8.4 `mysqldump --single-transaction`이 성공하는지, `SHOW GRANTS` 문자열과 거부 오류 번호가 기대와 같은지, TCP 접속이 거부되는지
- 시드가 모든 제약을 통과하는지, 복원 뒤 `SHOW CREATE TABLE`이 문자 그대로 같은지, 복원본 앱 API 응답에 예제 문자열이 있는지
- 러너에서 두 스택 순차 기동이 30분 한도 안에 끝나는지

이 점검이 통과해도 남는 것(운영 준비 아님): 실제 서버·실데이터 복원, 호스트 밖 암호화 보관·보존 기간·주기·RPO/RTO·담당자, 앱 쓰기 중 백업의 일관성, 데이터 크기와 소요 시간, Redis·R2 복구와 DB↔객체 대조, 계정·권한의 복구, `workflow_dispatch` 수동 실행(워크플로가 기본 브랜치에 있어야 함).
