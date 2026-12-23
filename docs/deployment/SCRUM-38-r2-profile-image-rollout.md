# SCRUM-38 운영 프로필 이미지 503 해결 배포 절차

- 작성일 2026-12-04, 브랜치 `chore/SCRUM-38-r2-deploy-preflight`, 대상 `dev` `632a69d6e0d51181b3e5df06d0bcb9bc0a4b780d`.
- **운영 서버·운영 DB·실제 R2에는 아무것도 실행하지 않았다.** 검증한 것과 하지 않은 것은 §10.
- **`b03d965` 앱이 새 Flyway 이력 위에서 기동하는지(이미지 롤백)는 아직 실행으로 확인되지 않았다.** 로컬 compose 시나리오가 그 단계에 닿기 전에 중단됐다(§2-4, §10).
- 배경: [단일 비공개 버킷](SCRUM-32-private-bucket-delivery.md), [EC2 HTTPS 배포](SCRUM-76-ec2-https-deployment.md), [비밀·백업](SCRUM-52-deployment-preparation.md).

> 후속 결과 (2026-12-23 기준): 이 문서는 2026-12-04 시점의 절차이며 위 "운영에 아무것도 실행하지 않았다"와 §1의 `IMAGE_STORAGE=none`은 그 날짜의 상태다. 이후 운영에서는 2026-12-17 QA에서 프로필 이미지 업로드·교체·삭제가 확인됐다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 1-14). 이 절차의 대상 `632a69d`보다 뒤에 프로필 이전 객체 삭제 기록·재시도(PR #46, [기록](../verification/SCRUM-36-profile-image-cleanup.md))가 `dev`에 병합됐다. 운영에서 R2를 켠 날짜와 이 절차의 §10 미검증 항목(이미지 롤백 등)의 실행 결과는 기록을 찾지 못했다.

## 1. 상태와 범위

2026-12-04 읽기 전용 확인(조정자 보고, 이 작업에서 재확인하지 않음):

| 항목 | 값 |
| --- | --- |
| 앱 | `agrihungry-be:b03d9658b52e` |
| 설정 | `IMAGE_STORAGE=none`, `POST_IMAGE_STORAGE=none`, R2·`IMAGE_DELIVERY_BASE_URL` 미설정 |
| 공개 이미지 경로 | Caddy 경유·호스트 로컬 모두 404 `RESOURCE_NOT_FOUND` |
| 버킷 | `agrimate-asset` 비공개로 생성. 앱↔R2 수명주기는 별도 격리 검증 완료 |

원인은 두 가지다. 저장소가 `none`이라 업로드가 503이고, `b03d965`에는 앱 전달 경로 자체가 없다. **새 이미지와 설정 변경이 모두 필요하다.**

이번에 켜는 것은 **프로필 이미지**뿐이다. 게시글 이미지(`POST_IMAGE_STORAGE`)는 `none`으로 둔다.

`b03d965` → `632a69d`에는 이미지 전달 외의 변경도 함께 배포된다.

| 변경 | 배포 영향 |
| --- | --- |
| PR #38 비공개 버킷 앱 전달 | 새 설정 `IMAGE_DELIVERY_BASE_URL`, 새 경로 `/api/v1/profile-images/**` |
| PR #36 가입 문서 버전 | **마이그레이션 `V202612031000`**(NULL 컬럼 1개 추가). 승인 버전을 설정하지 않으면 `agreements.documentVersion`을 **보낸** 가입은 400 `TERMS_VERSION_MISMATCH`가 된다(이전 앱은 무시할 것으로 예상, 실행하지 않음) |
| PR #37 알림 SSE | 새 스트림 경로 |
| PR #16 가격 조회 API | `prod`에서는 꺼짐(503 `PRICE_API_UNAVAILABLE`) |

Flyway 마이그레이션 차이는 위 1개이고, `deploy/` 차이는 `prod.env.example` 2줄뿐이다(`Caddyfile`·compose 파일 동일).

## 2. 먼저 필요한 것

### 2-1. R2 자격 파일 (유일한 외부 입력)

**EC2 호스트의 파일**로 준비한다. 값은 채팅·Jira·Notion·커밋·명령행 인자에 넣지 않는다.

- 경로: 예 `~/r2.cred`, 소유자 = 배포 계정, 권한 `600`(또는 `400`).
- 만들기: 호스트에서 `umask 077; nano ~/r2.cred`, 또는 PC의 파일을 `scp -i <개인키> r2.cred ubuntu@<EC2_IP>:r2.cred` 뒤 `chmod 600 ~/r2.cred`. Windows의 CRLF·BOM은 허용한다.
- 형식: `KEY=VALUE` 줄, 따옴표·공백 없음.

```
R2_ACCOUNT_ID=
R2_ACCESS_KEY_ID=
R2_SECRET_ACCESS_KEY=
```

- 키는 **`agrimate-asset` 버킷에만 적용한 Object Read & Write** R2 API 토큰의 S3 호환 *Access Key ID*와 *Secret Access Key*다.
- `R2_ACCOUNT_ID`는 32자리 16진수다. 버킷에 관할 구역(EU 등)이 있으면 `R2_ENDPOINT=https://<S3 API 호스트>` 줄을 더한다.

### 2-2. 콘솔·FE 확인

- [ ] Cloudflare: `agrimate-asset`의 r2.dev 공개 URL **비활성**, custom domain **없음**. 앱은 이를 확인하지 못한다.
- [ ] Vercel: 배포 중인 FE 빌드가 가입 요청에 `documentVersion`을 보내지 않는다. 2026-12-04 GitHub 읽기 기준으로 FE `main` `61cedb9`의 `signup.js`에는 이 필드가 없고, FE `dev` `bdbe91a`는 `VITE_SIGNUP_*` 설정이 갖춰졌을 때만 보낸다. **실제 배포된 커밋과 환경 변수는 확인하지 않았다.**
- [ ] 짧은 중단을 허용하는 시간대(§6).

### 2-3. 도구 두 개를 호스트에 두기

새 스크립트는 `632a69d`에 없다. 이 브랜치의 두 파일을 저장소 밖에 복사한다(PC에서).

```bash
ssh -i <개인키> ubuntu@<EC2_IP> 'mkdir -p ~/scrum38-tools'
scp -i <개인키> deploy/image-env.sh deploy/smoke-profile-image.sh ubuntu@<EC2_IP>:scrum38-tools/
```

이 브랜치를 `dev`에 병합한 뒤 그 커밋을 배포해도 된다(마이그레이션·앱 소스 변경 없음).

### 2-4. 배포 전에 통과시킬 격리 점검

- [ ] GitHub Actions `scrum38-r2-rehearsal`(또는 운영 EC2가 아닌 **여유 메모리 4GiB 이상**의 Docker 호스트에서 `bash scripts/verify/scrum38-r2-rollout/run.sh`)이 **`점검 결과: 통과`**로 끝난다. 이 점검의 3~10단계(적용, 가짜 R2 수명주기, 이전 앱 롤백, DB 복원)는 **한 번도 실행되지 않았으므로** 점검 스크립트 자체의 결함이 처음 드러날 수 있다. 실행 방법과 판정은 §10의 "격리 리허설 workflow".

통과 없이 배포하면, `632a69d`에 문제가 생겼을 때 `b03d965` 이미지로 돌아갈 수 있는지 모르는 상태다. 그 경우 남는 수단은 새 이미지에서 이미지 저장만 끄기(§9-1)와, 백업 뒤 데이터를 잃는 DB 복원(§9-3)이다.

## 3. 설정 값과 컨테이너 전달

`deploy/prod.env` 전체가 compose의 `env_file`로 app 컨테이너에 들어가고, `application.yml`의 `${...}`가 읽는다. `--env-file`은 compose 파일의 `${...}` 보간용이다. `compose.https.yaml`의 `environment`가 덮는 것은 `AUTH_TRUSTED_PROXIES`·`SERVER_FORWARD_HEADERS_STRATEGY`뿐이라 아래 값은 파일 그대로 전달된다. `restart`로는 바뀐 파일이 반영되지 않는다. app을 다시 만들어야 한다.

| 변수 | 배포 값 | 누가 넣나 |
| --- | --- | --- |
| `APP_IMAGE` | `agrihungry-be:632a69d6e0d5` | §6의 `sed` |
| `IMAGE_STORAGE` | `r2` | `image-env.sh apply` |
| `R2_BUCKET` | `agrimate-asset` | 〃 |
| `R2_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` | 자격 파일의 값(비밀) | 〃 |
| `R2_ENDPOINT` | 비움(관할 구역일 때만) | 〃 |
| `IMAGE_DELIVERY_BASE_URL` | `https://api.agrimate.site`(`API_SITE_ADDRESS`에서 만든다) | 〃 |
| `COMMUNITY_IMAGE_BASE_URL` | 비움. 값이 있으면 기동 거부 | 〃 |
| `POST_IMAGE_STORAGE` | `none` | 〃 |
| `SIGNUP_DOCUMENT_VERSION`, `…_REQUIRED` | 넣지 않는다(기본: 빈 값·`false`) | — |

저장소 생성 때 R2를 호출하지 않으므로 **틀린 key로도 앱은 정상 기동하고 헬스가 UP일 것이다**(코드 확인). 설정의 옳고 그름은 §7의 업로드 점검으로 판정한다.

## 4. 배포 전 확인과 백업 (EC2, 서비스 영향 없음)

### 4-1. 현재 상태 기록

```bash
cd ~/agrihungry-be && git rev-parse HEAD && git status --short --untracked-files=no
cd deploy
grep '^APP_IMAGE=' prod.env
docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$(bash dc.sh ps -q app)"   # 이 deploy/ 디렉터리여야 한다
docker image inspect -f '{{.Id}}' agrihungry-be:b03d9658b52e                                                      # 롤백 이미지가 남아 있어야 한다
bash dc.sh ps; free -h; df -h /; uname -m

fp() {
  for s in caddy mysql redis; do docker inspect -f "$s {{.Id}} {{.State.StartedAt}}" "$(bash dc.sh ps -q $s)"; done
  openssl s_client -connect 127.0.0.1:443 -servername api.agrimate.site </dev/null 2>/dev/null | openssl x509 -noout -serial -fingerprint -sha256
}
fp | tee ~/scrum38-before.txt
```

### 4-2. DB 백업

백업 계정이 없을 때만 만든다(운영 DB에 계정 1개 추가). 비밀번호는 명령행에 나타나지 않는다.

```bash
{
  printf "CREATE USER IF NOT EXISTS 'backup'@'localhost' IDENTIFIED BY '%s';\n" "$(cat secrets/mysql_backup_password)"
  echo "GRANT SELECT, SHOW VIEW, TRIGGER ON agrihungry.* TO 'backup'@'localhost';"
} | bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot'
```

```bash
set -o pipefail
install -d -m 700 ~/agrihungry-backups
dump=~/agrihungry-backups/before-632a69d-$(date -u +%Y%m%dT%H%M%SZ).sql.gz
( umask 077; bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysqldump -ubackup --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' </dev/null | gzip > "$dump" ) \
  && gzip -t "$dump" && gunzip -c "$dump" | tail -n 1 | grep '^-- Dump completed' && sha256sum "$dump"
```

마지막 두 줄(`-- Dump completed …`, 해시)이 나오지 않으면 백업이 없는 것이다. 덤프에는 개인정보가 있다. 호스트 밖 사본은 접근이 제한된 곳에 두고 보존 기한 뒤 지운다.

### 4-3. 복원 연습

네트워크가 없는 일회용 MySQL에 넣어 본다(이 절차의 복원은 로컬에서 끝까지 실행하지 못했다, §10). **`free -h`의 available이 1GiB 미만이면 운영 호스트에서 하지 않는다**(운영 컨테이너가 OOM으로 죽을 수 있다). 다른 Docker 호스트에서 한다.

```bash
( umask 077; printf 'MYSQL_ROOT_PASSWORD=%s\nMYSQL_DATABASE=agrihungry\n' "$(openssl rand -hex 24)" > ~/restore.env )
docker run -d --name restore-check --network none --memory 700m --env-file ~/restore.env mysql:8.4 --skip-log-bin
q() { docker exec -i restore-check sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -h127.0.0.1 -uroot -N -B agrihungry'; }
until echo 'SELECT 1' | q >/dev/null 2>&1; do sleep 2; done      # 기동 대기. 3분이 넘으면 docker logs restore-check
gunzip -c "$dump" | q
echo 'SELECT COUNT(*) FROM flyway_schema_history WHERE success=1; SELECT COUNT(*) FROM member' | q      # 9와 운영 회원 수
docker rm -f -v restore-check; rm ~/restore.env
```

### 4-4. 기존 이미지 URL 조사 (읽기 전용)

```bash
bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysql -ubackup agrihungry' <<'SQL'
SELECT status, profile_image_key IS NOT NULL AS owned_key,
       SUBSTRING_INDEX(SUBSTRING_INDEX(profile_image_url, '/', 3), '/', -1) AS url_host, COUNT(*) AS members
  FROM member
 WHERE profile_image_url IS NOT NULL OR profile_image_key IS NOT NULL
 GROUP BY status, owned_key, url_host;
SELECT storage, post_id IS NULL AS temporary, COUNT(*) AS images FROM post_image GROUP BY storage, temporary;
SQL
```

저장소가 계속 `none`이었다면 결과가 없을 것으로 예상한다. **행이 하나라도 나오면 멈추고 판단한다.**

| 결과 | 의미 |
| --- | --- |
| `owned_key=0` | 저장 URL을 그대로 내린다. 그 호스트가 닫힌 버킷이면 깨진 채로 남는다 |
| `owned_key=1` | 앱 URL로 바뀌어 `agrimate-asset`의 같은 키를 읽는다. 객체가 없으면 404 |
| `post_image`의 `LEGACY_PUBLIC` | URL이 앱 경로로 바뀌고 `agrimate-asset`에서 읽는다. 객체를 먼저 같은 키로 복사해야 한다 |

## 5. 이미지 빌드 (EC2, 서비스는 계속 이전 버전)

```bash
cd ~/agrihungry-be
git fetch origin dev && git checkout --detach 632a69d6e0d51181b3e5df06d0bcb9bc0a4b780d
git diff --stat b03d9658b52e58ad1f9c24ab424a38ab65929af4 HEAD -- deploy src/main/resources/db/migration   # prod.env.example, V202612031000 두 파일
bash deploy/build-image.sh                                                                                  # 마지막 줄 agrihungry-be:632a69d6e0d5
docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' agrihungry-be:632a69d6e0d5
```

- 빌드(Maven·JDK 25)는 운영 서비스와 메모리를 나눠 쓴다. 여유가 부족하면 같은 아키텍처의 다른 호스트에서 만들어 `docker save` → `docker load`한다.
- `docker image prune`을 하지 않는다. 이전 이미지가 롤백 수단이다.
- **`dc.sh pull`, 서비스 이름 없는 `dc.sh up -d`, `down`을 쓰지 않는다.** `mysql:8.4` 등은 부동 태그라 DB·Redis·Caddy가 다시 만들어질 수 있다. `down -v`는 DB·세션·인증서를 지운다.

## 6. 적용 (여기부터 중단 발생)

```bash
cd ~/agrihungry-be/deploy
DEPLOY_DIR=$PWD bash ~/scrum38-tools/image-env.sh apply ~/r2.cred     # prod.env를 secrets/에 백업하고 설정, check까지
sed -i 's|^APP_IMAGE=.*|APP_IMAGE=agrihungry-be:632a69d6e0d5|' prod.env
bash dc.sh config --quiet

bash dc.sh up -d --no-deps --pull never app
for i in $(seq 90); do curl -fsS http://127.0.0.1:8080/actuator/health && break; sleep 2; done; echo
DEPLOY_DIR=$PWD bash ~/scrum38-tools/image-env.sh check-container      # 비밀은 전달 여부만 본다
bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysql -ubackup -N -B agrihungry -e "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1"'   # 202612031000 1
fp | diff ~/scrum38-before.txt - && echo 'caddy·mysql·redis·인증서 불변'
```

**무중단이 아니다.** 앱 인스턴스가 하나라 app을 다시 만드는 동안 Caddy는 502를 낸다. 처리 중이던 요청은 끊길 수 있다. Redis와 `JWT_SECRET`은 그대로라 기존 로그인 세션은 유지된다. 중단 시간은 재지 않았다.

## 7. 검증

```bash
bash smoke.sh https://api.agrimate.site https://app.agrimate.site                                  # 기존 인증 점검
bash ~/scrum38-tools/smoke-profile-image.sh https://api.agrimate.site https://app.agrimate.site    # 업로드→표시→교체→해제
```

- 둘 다 합성 계정(`…@example.invalid`)을 남긴다. `smoke.sh`의 마지막 점검은 이 출발지의 가용성 조회 한도를 1분 동안 다 쓴다.
- 이미지 점검은 8x8 PNG 두 개를 올리고 해제한다. 출력된 객체 키 두 개가 **R2 콘솔에 없는지** 확인한다(삭제 실패는 API 응답에 드러나지 않는다).
- 브라우저: `https://app.agrimate.site`에서 시험 계정으로 사진을 올려 프로필에 보이는지 확인하고 지운다. 스크립트는 FE 화면을 확인하지 않는다.
- Cloudflare에서 r2.dev 비활성·custom domain 없음을 다시 본다.

## 8. 실패 시 대응

| 증상 | 확인 | 대응 |
| --- | --- | --- |
| `apply` 실패 | 출력된 키·줄 번호 | 자격 파일을 고치고 다시 실행. 입력 오류면 `prod.env`는 바뀌지 않았다 |
| 3분 안에 헬스 UP이 아님 | `bash dc.sh logs --tail 100 app` (설정 거부 메시지, Flyway 오류) | 설정 거부면 §9-1, 그 밖은 §9-2 |
| Flyway 실패 | `flyway_schema_history`의 `success=0` 행 | §9-2 후 원인 확인. 실패 행이 남은 상태의 기동은 검증하지 않았다. 컬럼이 추가되지 않았음을 확인한 뒤 실패 행을 지우는 것은 DB 쓰기이므로 백업 후 담당자가 한다 |
| `smoke.sh` 실패 | 실패한 항목 | §9-2 |
| 업로드 503 | `bash dc.sh logs --since 10m app \| grep 'profile image upload failed'`의 원인(거부·버킷 없음·접속 실패) | 토큰 범위·계정 ID·key를 고쳐 `apply` → `bash dc.sh up -d --no-deps --pull never app`. 시간 안에 못 고치면 §9-1 |
| 업로드 200, 표시 404·503 | 앱 로그의 `public image …` | 버킷 이름·토큰의 읽기 권한 확인. 고치지 못하면 §9-1 |
| 점검 뒤 이미지·객체가 남음 | 스크립트의 정리 메시지, R2 콘솔 | 콘솔에서 그 키만 삭제 |

## 9. 롤백

`apply`를 여러 번 했다면 **가장 오래된** `secrets/prod.env.before-image-*` 백업이 원래 설정이다.

### 9-1. 이미지 문제만이면: 새 앱을 유지하고 저장만 끄기

```bash
cd ~/agrihungry-be/deploy
orig=$(ls secrets/prod.env.before-image-* | head -n 1)
cp "$orig" prod.env && chmod 600 prod.env
sed -i 's|^APP_IMAGE=.*|APP_IMAGE=agrihungry-be:632a69d6e0d5|' prod.env
bash dc.sh up -d --no-deps --pull never app
for i in $(seq 90); do curl -fsS http://127.0.0.1:8080/actuator/health && break; sleep 2; done; echo
```

업로드는 다시 503이 되고, 그 사이 올린 이미지는 표시되지 않는다(객체와 DB 값은 남는다). DB 스키마와 앱이 같은 세대다. 저장소 `none`인 새 앱의 compose 기동은 CI(`d5c9aeb`)에서만 확인됐다.

### 9-2. 이전 앱과 원래 설정으로 되돌리기

**새 Flyway 이력 위의 `b03d965` 기동은 실행으로 확인되지 않았다(§2-4).** 근거는 설정·코드 확인뿐이다: `b03d965`는 Flyway의 기본값(적용된 미래 버전 무시, `*:future`)을 바꾸지 않고, Hibernate `validate`는 늘어난 NULL 컬럼을 문제 삼지 않는다. 이전 앱이 뜨지 않으면 §9-1로 돌아온다.

```bash
cd ~/agrihungry-be/deploy
orig=$(ls secrets/prod.env.before-image-* | head -n 1)
grep -E '^(APP_IMAGE|IMAGE_STORAGE)=' "$orig"            # b03d9658b52e, none
cp "$orig" prod.env && chmod 600 prod.env
bash dc.sh up -d --no-deps --pull never app
for i in $(seq 90); do curl -fsS http://127.0.0.1:8080/actuator/health && break; sleep 2; done; echo
```

DB는 되돌리지 않는다. 되돌린 뒤 `smoke.sh`를 다시 돌린다. 예상되는 상태(코드 확인, 실행하지 않음):

- 업로드는 다시 503이다.
- 새 앱에서 올린 회원은 저장된 앱 URL이 그대로 내려가지만 이전 앱에 그 경로가 없어 **깨진 이미지**가 된다. 객체와 `profile_image_key`는 남고, 다시 전진하면 표시된다.
- 이 상태에서 해제하면 DB만 지워지고 객체는 고아로 남는다.
- 그동안의 가입은 `document_version`이 NULL이다.
- 버킷의 공개 접근을 켜지 않는다.

### 9-3. DB 복원 (최후 수단)

DB가 손상됐을 때만, 책임자가 **백업 뒤에 생긴 모든 데이터가 사라지는 것**을 확인하고 한다. 앱 계정 권한은 유지된다.

```bash
cd ~/agrihungry-be/deploy
bash dc.sh stop app
# 지우기 전에 현재 상태를 4-2의 방법으로 한 번 더 덤프한다.
bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot -e "DROP DATABASE agrihungry; CREATE DATABASE agrihungry CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"' </dev/null
gunzip -c <배포 전 덤프> | bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot agrihungry'
cp <원래 prod.env 백업> prod.env && chmod 600 prod.env && bash dc.sh up -d --no-deps --pull never app
```

Redis 세션은 되돌아가지 않는다. R2 객체도 DB와 함께 되돌아가지 않는다.

### 9-4. 끝난 뒤

- 자격 파일은 비밀번호 관리자에 옮긴 뒤 `shred -u ~/r2.cred`.
- `secrets/prod.env.before-image-*`에는 모든 비밀이 있다. 롤백 기간이 끝나면 지운다.

## 10. 검증 증거와 경계

### GitHub Actions (2026-12-04 `gh`로 결과만 읽음)

| 실행 | 대상 | 보여 주는 것 | 보여 주지 않는 것 |
| --- | --- | --- | --- |
| `ci` 47112698889 성공 | `dev` `632a69d` | Java 빌드·테스트 | 컨테이너·compose |
| `app-rollback-check` 47052456241 성공 | PR #38 `d5c9aeb` ↔ `58e7d12` | **마이그레이션이 같은** 두 커밋의 앱 교체(전달 꺼짐) | **`b03d965` ↔ 새 Flyway 이력**, 전달 켬 |
| `deploy-stack` 47052456007, `https-stack` 47052456078, `restore-check` 47052456156 성공 | `d5c9aeb`(저장소 none) | 합성 compose 기동·Caddy·복원 | `632a69d`, 전달 켬 |

`SignupConsentVersionMigrationTest`(`ci`)는 새 컬럼이 있는 DB에 이전 형태의 INSERT가 성공함을 SQL 수준에서 본다. 이전 앱의 기동은 아니다.

### 격리 리허설 workflow (추가했으나 아직 실행되지 않음)

`.github/workflows/scrum38-r2-rehearsal.yml`: GitHub-hosted `ubuntu-24.04` 러너에서 `run.sh`를 실행한다. 이전 `b03d9658b52e58ad1f9c24ab424a38ab65929af4`, 대상 `632a69d6e0d51181b3e5df06d0bcb9bc0a4b780d`를 workflow에 고정했다.

- 실행: 리허설 파일(`scripts/verify/scrum38-r2-rollout/**`, `deploy/image-env.sh`, `deploy/smoke-profile-image.sh`, workflow)을 바꾸는 `dev` 대상 PR에서 자동. 그 밖의 PR에는 걸리지 않는다. `workflow_dispatch`는 이 파일이 기본 브랜치(`main`)에 들어간 뒤에야 수동 실행할 수 있다. 필수 체크로 지정하지 않는다.
- 격리: 저장소 Secrets 없음, 가짜 자격 증명·가짜 R2, compose 네트워크는 모두 internal이고 호스트 포트 게시 없음(기동 전 정의와 기동 뒤 컨테이너로 확인). 러너의 설치 서비스는 쓰지 않는다.
- 제한: 여유 메모리 4096MiB 미만이면 "미실행"(종료 코드 3, job 실패). 앱 이미지 빌드 각 15분, 시나리오 25분, 앱 기동 대기 420초(재시작·OOM이 보이면 즉시 실패).
- 증거: 아티팩트 `scrum38-r2-rehearsal-<run>-<attempt>`(14일)와 job 요약. 실패하면 컨테이너 상태(종료 코드·OOM·재시작), 가짜 비밀을 가린 로그, 러너 메모리·디스크·커널 OOM 기록이 남는다.
- 정리: 이 실행의 접두어(`s38pf-gh-<run>-<attempt>`) 자원만 지우고, 남으면 실패한다.
- 판정: **마지막 줄이 `점검 결과: 통과`이고 job이 성공**이어야 §2-4를 채운다. 요약에 `점검 결과` 줄이 없거나 "미실행"이면 통과가 아니다. 통과해도 아래 "확인하지 않은 것"의 실제 EC2·실제 R2 항목은 남는다.

### 로컬: 컨테이너 없는 시험

`bash scripts/verify/scrum38-r2-rollout/offline_test.sh`, 2026-12-04. Windows Git Bash에서 37항목 통과. 일회용 `python:3.13-slim` 컨테이너(Linux, 실제 권한 비트)에서 36항목 통과(compose 해석 1항목은 docker가 없어 건너뜀).

- `image-env.sh`: 잘못된 자격 파일(권한, 누락, 따옴표, 허용 밖 문자) 거부와 `prod.env` 불변, 백업, 대상 키만 변경, CRLF·BOM 입력, 재실행 동일, `check` 실패 조건, 출력에 비밀 없음.
- `docker compose config`: 적용한 이미지 설정이 app 서비스 환경에 그대로 들어간다.
- `smoke-profile-image.sh`: **가짜 API**에 대해 정상 흐름 통과, 업로드 503·이전 URL 잔존·다른 바이트를 검출, 실패 뒤 이미지 해제, 토큰 미출력.
- `run.sh`가 접두어 없는 정리·다른 접두어를 거부하고 docker에 접속하지 못하면 정리를 성공으로 보고하지 않는다. `diagnose.sh`가 가짜 비밀·토큰·refresh 쿠키를 가린다(docker 대역).
- 그 밖에 같은 날 확인: `shellcheck` 0.9.0(`run.sh`가 쓰는 범위), `actionlint`, 격리 판정 `jq` 식을 `b03d965` compose 해석 결과에 적용(점검 덮어쓰기 있으면 참, 없으면 거짓), `run.sh cleanup`을 실제 Docker의 시험용 접두어 자원(기동하지 않은 컨테이너·네트워크·볼륨)에 실행해 그것만 삭제, 여유 메모리 1005MiB인 이 PC에서 `run.sh`가 "미실행"(3)으로 거부.
- 한계: 이 PC는 `chmod`가 반영되지 않아 권한 판정은 `stat` 대역이고, `jq`는 대역, `curl`은 시험 인증서를 넘기는 대역이다. `check-container`는 `dc.sh` 대역이다. 실제 앱의 동작은 증명하지 않는다.

### 로컬: compose 시나리오 (미완료)

아래는 커밋 `5d50315`의 점검 스크립트를 개발 PC에서 실행한 기록이다. 그 뒤의 스크립트 수정(시간 제한·증거·정리, 오탐·미탐 가능 지점)을 반영한 `run.sh` 전체 실행은 없다.

`bash scripts/verify/scrum38-r2-rollout/run.sh`: `b03d965`·`632a69d` 이미지를 빌드하고 `deploy/` compose를 internal 네트워크에서 가짜 R2·가짜 비밀로 실행한다.

| 단계 | 결과 |
| --- | --- |
| 두 커밋의 앱 이미지 빌드, 배포 스크립트 두 개의 `bash -n`·`shellcheck` | 통과 |
| 1. `b03d965` + 그 커밋의 `deploy/`, 저장소 none | 통과: 헬스 UP, Caddy HTTPS(내부 CA), Flyway 9개, 가입·로그인, **업로드 503 `IMAGE_STORAGE_UNAVAILABLE`, 공개 이미지 경로 404 `RESOURCE_NOT_FOUND`**(운영 관찰의 404 재현) |
| 2. 백업 계정 생성, `mysqldump \| gzip`과 완료 표시, URL 조사 SQL(백업 계정) | 통과 |
| 2. 일회용 MySQL 복원 연습 | **미완료**: 한 번은 점검의 시간 제한(590초), 한 번은 PC의 메모리 부족으로 중단됐다 |
| 3~10. 적용·업그레이드, 가짜 R2 업로드·삭제, 틀린 key, **이전 앱 롤백**, 재전진, DB 복원 | **실행되지 않음** |

별도의 한 번은 MySQL 최초 초기화가 compose의 대기 시간을 넘겨 1단계에서 실패했다(점검 덮어쓰기에서만 대기 시간을 늘렸다. 초기화가 끝난 운영 DB에는 해당하지 않는다). 중단된 실행의 컨테이너·볼륨·네트워크는 지웠다.

### 확인하지 않은 것

- 컨테이너에서 전달을 켠 `632a69d` 앱의 기동과 업로드·표시·삭제(앱↔R2 수명주기의 별도 격리 검증은 조정자 보고).
- **`b03d965` 앱 ↔ `V202612031000`이 적용된 DB**, §4-3·§9의 복원·롤백 명령, §6의 적용 명령.
- 실제 EC2: 아키텍처, 빌드 메모리·시간, 중단 시간, 기존 DB의 데이터와 크기, 백업 계정의 현재 상태.
- 실제 R2: 이 작업에서는 호출하지 않았다.
- 공개 CA 인증서, 보안 그룹, DNS, 브라우저·FE 화면, 부하.

## 11. 켠 뒤에도 남는 위험

- 업로드한 사진의 EXIF(촬영 위치 포함)를 제거하지 않고 공개한다(D11 미결).
- 공개 이미지 전달에 요청 빈도 제한이 없다. 조회가 앱 스레드·대역폭·R2 읽기를 쓴다.
- 이전 객체 삭제가 실패하면 재시도 없이 고아가 된다([SCRUM-38 검토](../verification/SCRUM-38-prerequisite-acceptance.md) §5). `V202612041000`이 없는 버전 기준이다. PR #46 이후 버전은 삭제를 기록·재시도한다([SCRUM-36 기록](../verification/SCRUM-36-profile-image-cleanup.md)). 그 버전의 배포 여부는 이 문서가 확인하지 않았다.
