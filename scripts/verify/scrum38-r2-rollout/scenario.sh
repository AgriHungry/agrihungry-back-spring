#!/usr/bin/env bash
# SCRUM-38 격리 점검 본문. run.sh가 만든 점검 컨테이너 안에서만 실행한다.
# 이전(운영과 같은 커밋) 앱 기동 → 현재 상태 재현 → 백업·복원 연습 → 이미지 설정 적용 → app만 교체 → 이미지 점검
#   → 실패 상황 → 이전 앱 롤백(새 Flyway 이력) → 다시 전진 → DB 복원 연습.
# 절차 문서(docs/deployment/SCRUM-38-r2-profile-image-rollout.md)의 명령을 그대로 쓴다. 비밀 값은 모두 즉석에서 만든 가짜다.
set -euo pipefail
umask 077

: "${STACK:?}" "${COMPOSE_PROJECT_NAME:?}" "${OLD_IMAGE:?}" "${NEW_IMAGE:?}" "${TOOL_CONTAINER:?}"
cd "$STACK/deploy"

BASE=https://api.preflight.internal
ORIGIN=https://app.preflight.internal
WORK=$(mktemp -d)
FAILED=0

step() { printf '\n== %s\n' "$*"; }
pass() { echo "PASS  $1"; }
# 실패한 시점의 app 로그를 남긴다(뒤 단계가 app 컨테이너를 다시 만들면 사라진다).
fail() { echo "FAIL  $1"; FAILED=1; bash "$STACK/tools/diagnose.sh" app 40 || true; }
must() { local name=$1; shift; if "$@"; then pass "$name"; else fail "$name"; echo "중단"; exit 1; fi; }
check() { local name=$1; shift; if "$@"; then pass "$name"; else fail "$name"; fi; }
dc() { bash dc.sh "$@"; }

root_sql() { dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot -N -B agrihungry -e "$1"' sh "$1" </dev/null; }
flyway_versions() { root_sql "SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank" | tr '\n' ' '; }

app_health() { [[ $(curl -fsS --max-time 3 http://10.213.80.3:8080/actuator/health 2>/dev/null) == *'"status":"UP"'* ]]; }
# 새로 만든 app이 헬스 UP이 될 때까지. 한 번이라도 재시작·OOM이 있으면 기동 실패이므로 기다리지 않는다(restart: unless-stopped의 충돌 반복).
wait_app() {
  local deadline=$((SECONDS + 420)) state
  while ((SECONDS < deadline)); do
    app_health && return 0
    state=$(docker inspect -f 'oom={{.State.OOMKilled}} restarts={{.RestartCount}}' "$(dc ps -a -q app)") || return 1
    [[ $state == "oom=false restarts=0" ]] || { echo "      app 기동 실패: $state"; return 1; }
    sleep 1
  done
  echo "      app이 420초 안에 헬스 UP이 되지 않았다."
  return 1
}

# ---- HTTP (Caddy 경유)
STATUS=000
request() { local method=$1 path=$2; shift 2; : > "$WORK/body"; STATUS=$(curl -sS --max-time 30 -X "$method" -D "$WORK/headers" -o "$WORK/body" -w '%{http_code}' "$@" "$BASE$path") || STATUS=000; }
code() { jq -r '.code // empty' "$WORK/body" 2>/dev/null || true; }
expect() { [[ $STATUS == "$1" && ( -z ${2:-} || $(code) == "$2" ) ]] || { echo "      기대=$1 ${2:-} 실제=$STATUS $(code)"; return 1; }; }
make_account() { # 이름
  local suffix password
  suffix=$(openssl rand -hex 3); password=$(openssl rand -hex 24)
  printf '{"email":"%s-%s@example.invalid","password":"%s","nickname":"%s%s","agreements":{"terms":true,"privacy":true,"marketing":false}}' "$1" "$suffix" "$password" "$1" "$suffix" > "$WORK/$1.signup"
  printf '{"email":"%s-%s@example.invalid","password":"%s"}' "$1" "$suffix" "$password" > "$WORK/$1.login"
  request POST /api/v1/members -H 'Content-Type: application/json' --data-binary "@$WORK/$1.signup"; expect 201
}
login() { # 이름
  local token cookie
  request POST /api/v1/auth/login -H 'Content-Type: application/json' --data-binary "@$WORK/$1.login"; expect 200 || return 1
  token=$(jq -r '.accessToken // empty' "$WORK/body") || return 1
  cookie=$(tr -d '\r' < "$WORK/headers" | grep -i '^set-cookie: refresh_token=' | sed 's/^[^:]*: //; s/;.*//') || return 1
  [[ -n $token && -n $cookie ]] || return 1
  printf 'Authorization: Bearer %s\n' "$token" > "$WORK/$1.bearer"
  printf 'Cookie: %s\n' "$cookie" > "$WORK/$1.cookie"
}
refresh() { printf '{}' > "$WORK/empty"; request POST /api/v1/auth/refresh -H 'Content-Type: application/json' -H "Origin: $ORIGIN" -H "@$WORK/$1.cookie" --data-binary "@$WORK/empty"; expect 200; }
member_id() { request GET /api/v1/members/me -H "@$WORK/$1.bearer"; expect 200 >&2 && jq -r .memberId "$WORK/body"; }
upload() { request PUT /api/v1/members/me/profile-image -H "@$WORK/$1.bearer" -F "file=@$WORK/red.png;type=image/png"; }
upload_ok() { upload "$1"; expect 200 && jq -r '.profileImageUrl // empty' "$WORK/body" > "$WORK/$1.url" && grep -q "^$BASE/api/v1/profile-images/" "$WORK/$1.url"; }
upload_fails_503() { upload "$1"; expect 503 IMAGE_STORAGE_UNAVAILABLE; }
image_get() { request GET "$1"; }
url_path() { local url; url=$(<"$WORK/$1.url"); printf '%s' "${url#"$BASE"}"; }
image_is() { image_get "$(url_path "$1")"; expect "$2" "${3:-}"; }
absent_route() { image_get /api/v1/profile-images/1/00000000-0000-0000-0000-000000000000.png; expect 404 "$1"; }

fingerprint() { # 컨테이너 ID·시작 시각(caddy·mysql·redis)과 인증서 일련번호
  local svc
  for svc in caddy mysql redis; do docker inspect -f "$svc {{.Id}} {{.State.StartedAt}}" "$(dc ps -q "$svc")" || return 1; done
  # 파이프로 잇지 않는다: x509가 먼저 끝나면 s_client가 SIGPIPE로 실패할 수 있다.
  openssl s_client -connect api.preflight.internal:443 -servername api.preflight.internal </dev/null > "$WORK/tls.txt" 2>/dev/null || return 1
  openssl x509 -in "$WORK/tls.txt" -noout -serial -fingerprint -sha256
}

# 격리 확인. 기동 전에는 해석된 compose 정의를(출력하지 않고 jq 판정만), 기동 뒤에는 실제 컨테이너·네트워크를 본다.
isolated_definition() {
  docker compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml -f compose.test.yaml config --format json \
    | jq -e '([.networks[] | .internal == true] | length > 0 and all) and ([.services[] | (.ports // []) | length] | add == 0)' >/dev/null
}
isolated_runtime() {
  local label="label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" id ids containers=0 networks=0
  ids=$(docker ps -aq --filter "$label") || return 1
  for id in $ids; do
    [[ $(docker inspect -f '{{len .HostConfig.PortBindings}}' "$id") == 0 ]] || return 1
    containers=$((containers + 1))
  done
  ids=$(docker network ls -q --filter "$label") || return 1
  for id in $ids; do
    [[ $(docker network inspect -f '{{.Internal}}' "$id") == true ]] || return 1
    networks=$((networks + 1))
  done
  echo "      컨테이너 $containers개, 네트워크 $networks개"
  ((containers == 5 && networks == 2))
}

printf 'iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR42mM4oaGBFTEMLQkAgl1GARdiiXUAAAAASUVORK5CYII=' | base64 -d > "$WORK/red.png"

# ---------------------------------------------------------------- 1
step "1. 이전 커밋의 deploy/로 운영과 같은 상태 기동(APP_IMAGE=이전, 이미지 저장소 none)"
must "스택 정의: 네트워크 모두 internal, 호스트 게시 포트 없음" isolated_definition
dc up -d --quiet-pull 2>&1 | tail -n 8
must "실행 중인 스택: 게시 포트 없음, 네트워크 internal" isolated_runtime
docker network connect "${COMPOSE_PROJECT_NAME}_edge" "$TOOL_CONTAINER"
must "이전 앱 헬스 UP" wait_app
for _ in $(seq 1 30); do
  dc exec -T caddy cat /data/caddy/pki/authorities/local/root.crt > "$WORK/caddy-root.crt" 2>/dev/null || true
  [[ -s $WORK/caddy-root.crt ]] && CURL_CA_BUNDLE="$WORK/caddy-root.crt" curl -fsS --max-time 3 "$BASE/actuator/health" >/dev/null 2>&1 && break
  sleep 1
done
export CURL_CA_BUNDLE="$WORK/caddy-root.crt"
must "Caddy 경유 HTTPS 헬스(내부 CA)" curl -fsS --max-time 5 -o /dev/null "$BASE/actuator/health"
check "Flyway 이력 9개(마지막 202612021000)" test "$(flyway_versions | wc -w) $(flyway_versions | awk '{print $NF}')" = "9 202612021000"
check "합성 회원 keep 가입·로그인(이전 앱)" make_account keep
check "keep 로그인" login keep
check "이전 앱: 업로드 503 IMAGE_STORAGE_UNAVAILABLE" upload_fails_503 keep
check "이전 앱: 공개 이미지 경로(Caddy 경유) 404 RESOURCE_NOT_FOUND" absent_route RESOURCE_NOT_FOUND

# ---------------------------------------------------------------- 2
step "2. 백업 계정·백업·URL 조사·복원 연습(문서의 명령)"
{
  printf "CREATE USER IF NOT EXISTS 'backup'@'localhost' IDENTIFIED BY '%s';
" "$(cat secrets/mysql_backup_password)"
  echo "GRANT SELECT, SHOW VIEW, TRIGGER ON agrihungry.* TO 'backup'@'localhost';"
} | dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot'
backup_dir="$STACK/backups"; install -d -m 700 "$backup_dir"
dump="$backup_dir/agrihungry-before.sql.gz"
dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysqldump -ubackup --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' </dev/null | gzip > "$dump"
dump_complete() { gzip -t "$1" && gunzip -c "$1" | tail -n 1 | grep -q '^-- Dump completed'; }
check "덤프 완료 표시·gzip 무결성" dump_complete "$dump"
survey() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysql -ubackup agrihungry' <<'SQL'
SELECT status, profile_image_key IS NOT NULL AS owned_key,
       SUBSTRING_INDEX(SUBSTRING_INDEX(profile_image_url, '/', 3), '/', -1) AS url_host, COUNT(*) AS members
  FROM member
 WHERE profile_image_url IS NOT NULL OR profile_image_key IS NOT NULL
 GROUP BY status, owned_key, url_host;
SELECT storage, post_id IS NULL AS temporary, COUNT(*) AS images FROM post_image GROUP BY storage, temporary;
SQL
}
check "URL 조사 SQL을 백업(읽기 전용) 계정으로 실행" survey
restore_rehearsal() { # 덤프
  local name="${COMPOSE_PROJECT_NAME}-restore" pw rc=1
  pw=$(openssl rand -hex 24)
  printf 'MYSQL_ROOT_PASSWORD=%s\nMYSQL_DATABASE=agrihungry\n' "$pw" > "$WORK/restore.env"
  docker run -d --name "$name" --network none --memory 700m --env-file "$WORK/restore.env" mysql:8.4 --skip-log-bin >/dev/null || return 1
  for _ in $(seq 1 150); do
    docker exec "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h127.0.0.1 -uroot -e "SELECT 1"' >/dev/null 2>&1 && break
    [[ $(docker inspect -f '{{.State.Running}}' "$name") == true ]] || break
    sleep 2
  done
  if gunzip -c "$1" | docker exec -i "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -h127.0.0.1 -uroot agrihungry'; then
    docker exec "$name" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h127.0.0.1 -uroot -N -B agrihungry -e "SELECT COUNT(*) FROM flyway_schema_history WHERE success=1; SELECT COUNT(*) FROM member"' | tr '\n' ' ' > "$WORK/restored"
    [[ $(<"$WORK/restored") == "9 $(root_sql 'SELECT COUNT(*) FROM member') " ]] && rc=0
    echo "      복원본: flyway·회원 수 = $(<"$WORK/restored")"
  fi
  if ((rc != 0)); then
    docker inspect -f '      복원 컨테이너: status={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}}' "$name"
    docker logs --tail 30 "$name" 2>&1 | sed "s/$pw/[REDACTED]/g" | cut -c1-300
  fi
  docker rm -f -v "$name" >/dev/null || return 1
  return $rc
}
check "일회용 MySQL(네트워크 없음)에 복원, Flyway 9·회원 수 일치" restore_rehearsal "$dump"

# ---------------------------------------------------------------- 3
step "3. 대상 커밋의 deploy/ 적용(checkout 대역)과 불변 확인"
for f in Caddyfile compose.prod.yaml compose.https.yaml; do
  check "운영 커밋과 대상 커밋의 deploy/$f 동일" cmp -s "$f" "$STACK/new-deploy/$f"
done
fingerprint > "$WORK/before.fp"

# ---------------------------------------------------------------- 4
step "4. image-env.sh apply / check"
image_env() { DEPLOY_DIR="$STACK/deploy" bash "$STACK/tools/image-env.sh" "$@"; }
access=$(openssl rand -hex 16); secret=$(openssl rand -hex 32); account=$(openssl rand -hex 16)
# 가짜 R2가 기대하는 access key는 compose 보간 값이므로 prod.env에 함께 둔다(점검 전용 줄).
sed -i "s/^FAKE_ACCESS_KEY=.*/FAKE_ACCESS_KEY=$access/" prod.env
dc up -d --no-deps fake-r2 2>&1 | tail -n 2
cred="$STACK/r2.cred"
# Windows에서 만든 파일을 가정해 BOM·CRLF를 섞는다.
printf '\xef\xbb\xbf# R2\r\nR2_ACCOUNT_ID=%s\r\nR2_ACCESS_KEY_ID=%s\r\nR2_SECRET_ACCESS_KEY=%s\r\nR2_ENDPOINT=https://fake-r2:9443\r\n' "$account" "$access" "$secret" > "$cred"
no_secret_in() { ! grep -qF -e "$secret" -e "$access" -e "$account" "$1"; }
sha_env() { sha256sum prod.env | cut -d' ' -f1; }

original=$(sha_env)
chmod 644 "$cred"
# 거부는 기대한 사유여야 한다(스크립트가 다른 이유로 죽은 것을 통과로 세지 않는다).
rejected() { # 기대하는 사유, image-env 인자...
  local reason=$1; shift
  if image_env "$@" > "$WORK/out" 2>&1; then return 1; fi
  grep -qF -- "$reason" "$WORK/out" || { echo "      기대한 사유가 아니다: $reason"; return 1; }
  no_secret_in "$WORK/out"
}
check "자격 파일 권한 644는 거부, 값 미출력" rejected "권한이 600 또는 400" apply "$cred"
printf 'R2_ACCOUNT_ID=%s\nR2_ACCESS_KEY_ID=%s\n' "$account" "$access" > "$WORK/partial.cred"
check "Secret 누락 자격 파일 거부" rejected "R2_SECRET_ACCESS_KEY 가 없거나" apply "$WORK/partial.cred"
printf '%s\n' "$secret" > "$WORK/pasted.cred"
check "키 이름 없이 비밀만 붙여 넣은 파일 거부(내용 미출력)" rejected "허용하지 않는 형식 또는 키" apply "$WORK/pasted.cred"
printf 'R2_ACCOUNT_ID=%s\nR2_ACCESS_KEY_ID=%s\nR2_SECRET_ACCESS_KEY="%s"\n' "$account" "$access" "$secret" > "$WORK/quoted.cred"
check "따옴표 붙은 값 거부" rejected "R2_SECRET_ACCESS_KEY 가 없거나" apply "$WORK/quoted.cred"
check "적용 전 prod.env(저장소 none)는 check 실패" rejected "FAIL  IMAGE_STORAGE" check
check "거부된 시도 뒤 prod.env 불변" test "$(sha_env)" = "$original"

chmod 600 "$cred"
apply_ok() { image_env apply "$cred" > "$WORK/out" 2>&1 || { cat "$WORK/out"; return 1; }; cat "$WORK/out"; no_secret_in "$WORK/out"; }
check "apply 성공, 출력에 비밀 없음" apply_ok
backup_env=$(ls secrets/prod.env.before-image-* | head -n1)
check "백업은 원본 그대로·권한 600" test "$(sha256sum "$backup_env" | cut -d' ' -f1) $(stat -c %a "$backup_env") $(stat -c %a prod.env)" = "$original 600 600"
only_expected_changes() {
  local changed
  changed=$(diff <(sed 's/=.*//' "$backup_env" | sort) <(sed 's/=.*//' prod.env | sort) | grep '^[<>]' | tr '\n' ' ')
  echo "      키 목록 차이: $changed"
  cmp -s <(grep -Ev '^(IMAGE_STORAGE|POST_IMAGE_STORAGE|IMAGE_DELIVERY_BASE_URL|COMMUNITY_IMAGE_BASE_URL|R2_[A-Z_]+)=' "$backup_env") \
         <(grep -Ev '^(IMAGE_STORAGE|POST_IMAGE_STORAGE|IMAGE_DELIVERY_BASE_URL|COMMUNITY_IMAGE_BASE_URL|R2_[A-Z_]+)=' prod.env)
}
check "이미지 키 밖의 줄은 바뀌지 않음" only_expected_changes
cp prod.env "$WORK/prod.env.applied"
sleep 1
check "다시 apply해도 같은 결과(중복 줄 없음)" apply_ok
check "재적용 결과 동일" cmp -s prod.env "$WORK/prod.env.applied"
printf 'COMMUNITY_IMAGE_BASE_URL=https://old.example.invalid\n' >> prod.env
check "공개 접두어가 있으면 check 실패" rejected "FAIL  COMMUNITY_IMAGE_BASE_URL" check
cp "$WORK/prod.env.applied" prod.env
printf 'APP_IMAGE_STORAGE=none\n' >> prod.env
check "relaxed binding override 키가 있으면 check 실패" rejected "지워야 하는 키: APP_IMAGE_STORAGE" check
cp "$WORK/prod.env.applied" prod.env

# ---------------------------------------------------------------- 5
step "5. APP_IMAGE 교체 후 app만 다시 생성"
sed -i "s|^APP_IMAGE=.*|APP_IMAGE=$NEW_IMAGE|" prod.env
dc config --quiet
probe() { while :; do printf '%s %s\n' "$(date +%s.%N)" "$(curl -s -o /dev/null --max-time 2 -w '%{http_code}' "$BASE/actuator/health")"; sleep 0.5; done; }
probe > "$WORK/probe.log" 2>/dev/null & probe_pid=$!
sleep 2
dc up -d --no-deps --pull never app 2>&1 | tail -n 3
must "새 앱 헬스 UP" wait_app
sleep 3
kill "$probe_pid"; wait "$probe_pid" 2>/dev/null || true
awk '$2 != 200 { if (!first) first = $1; last = $1; seen[$2]++ } END { if (!first) print "      Caddy 경유 비정상 응답 없음"; else { printf "      Caddy 경유 비정상 응답 구간 %.1f초:", last - first + 0.5; for (c in seen) printf " %s×%d", c, seen[c]; print "" } }' "$WORK/probe.log"
fingerprint > "$WORK/after.fp"
check "caddy·mysql·redis 컨테이너와 TLS 인증서 불변" cmp -s "$WORK/before.fp" "$WORK/after.fp"
check "Flyway 이력 10개(마지막 202612031000)" test "$(flyway_versions | wc -w) $(flyway_versions | awk '{print $NF}')" = "10 202612031000"
container_ok() { image_env check-container > "$WORK/out" 2>&1 || { cat "$WORK/out"; return 1; }; cat "$WORK/out"; no_secret_in "$WORK/out"; }
check "check-container 통과(값 미출력)" container_ok
check "이전 앱에서 만든 세션의 재발급 200" refresh keep
check "keep 재로그인" login keep

# ---------------------------------------------------------------- 6
step "6. 프로필 이미지 점검(smoke-profile-image.sh)과 기존 smoke.sh"
profile_smoke() { bash "$STACK/tools/smoke-profile-image.sh" "$BASE" "$ORIGIN" > "$WORK/smoke-image.log" 2>&1; local rc=$?; sed 's/^/      /' "$WORK/smoke-image.log"; return $rc; }
check "smoke-profile-image.sh 전체 통과" profile_smoke
r2_log() { dc logs --no-color --no-log-prefix fake-r2 2>&1; }
r2_log | sed 's/^/      fake-r2: /'
check "가짜 R2: 업로드 2·삭제 2, 남은 객체 0" test "$(r2_log | grep -c '^PUT /agrimate-asset/profile-images/.* 200') $(r2_log | grep -c '^DELETE /agrimate-asset/profile-images/.* 204') $(r2_log | tail -n1 | sed 's/.*objects=//')" = "2 2 0"
base_smoke() { bash smoke.sh "$BASE" "$ORIGIN" > "$WORK/smoke.log" 2>&1; local rc=$?; sed 's/^/      /' "$WORK/smoke.log"; return $rc; }
check "기존 smoke.sh 전체 통과(새 앱)" base_smoke

# ---------------------------------------------------------------- 7
step "7. 실패 상황: 틀린 R2 key"
sed -i "s/^R2_ACCESS_KEY_ID=.*/R2_ACCESS_KEY_ID=$(openssl rand -hex 16)/" prod.env
dc up -d --no-deps --pull never app 2>&1 | tail -n 1
must "틀린 key여도 앱은 기동·헬스 UP(기동 때 R2를 호출하지 않음)" wait_app
smoke_fails_at_upload() { if bash "$STACK/tools/smoke-profile-image.sh" "$BASE" "$ORIGIN" > "$WORK/bad.log" 2>&1; then return 1; fi; grep -F 'FAIL' "$WORK/bad.log" | sed 's/^/      /'; grep -q 'FAIL  업로드 200.*503 IMAGE_STORAGE_UNAVAILABLE' "$WORK/bad.log"; }
check "점검이 업로드 503에서 실패" smoke_fails_at_upload
# 로그는 파일로 받은 뒤 찾는다(grep -q가 먼저 끝나면 pipefail에서 실패로 보이고, 수집 실패는 "없음"으로 보인다).
app_log() { dc logs --no-color app > "$WORK/app.log" 2>&1 && [[ -s $WORK/app.log ]]; }
log_has_failure() { app_log && grep -q 'profile image upload failed' "$WORK/app.log"; }
check "앱 로그에 'profile image upload failed'" log_has_failure
app_log_clean() { app_log && ! grep -qF "$secret" "$WORK/app.log"; }
check "앱 로그에 secret access key 없음" app_log_clean
cp "$WORK/prod.env.applied" prod.env
sed -i "s|^APP_IMAGE=.*|APP_IMAGE=$NEW_IMAGE|" prod.env
dc up -d --no-deps --pull never app 2>&1 | tail -n 1
must "올바른 설정으로 복귀" wait_app

# ---------------------------------------------------------------- 8
step "8. 이미지를 남긴 상태에서 이전 앱으로 롤백(새 Flyway 이력 위)"
check "새 앱: keep 로그인" login keep
check "새 앱: keep 업로드" upload_ok keep
check "새 앱: keep 이미지 200" image_is keep 200
check "새 앱: 합성 회원 later 가입(새 앱에서 생성)" make_account later
check "later 로그인" login later
check "later 업로드" upload_ok later
cp "$backup_env" prod.env
chmod 600 prod.env
check "백업 prod.env 복원(APP_IMAGE=이전, 저장소 none)" grep -qx "APP_IMAGE=$OLD_IMAGE" prod.env
dc up -d --no-deps --pull never app 2>&1 | tail -n 1
must "이전 앱이 V202612031000이 적용된 DB에서 기동·헬스 UP" wait_app
dc logs --no-color --no-log-prefix app 2>&1 | grep -iE 'flyway|migrat|schema' | grep -E 'WARN|newer|version' | cut -c1-220 | sed 's/^/      /' || true
check "Flyway 이력 10개 유지" test "$(flyway_versions | wc -w)" = 10
check "이전 앱: 새 앱에서 만든 세션 재발급 200" refresh later
check "이전 앱: keep·later 로그인" login keep
check "이전 앱: later 로그인" login later
check "이전 앱: 새 가입 201(document_version 컬럼을 모르는 INSERT)" make_account rolled
consents_unversioned() {
  local total unversioned
  total=$(root_sql 'SELECT COUNT(*) FROM member_signup_consent') || return 1
  unversioned=$(root_sql 'SELECT COUNT(*) FROM member_signup_consent WHERE document_version IS NULL') || return 1
  echo "      동의 기록 $total건 중 document_version NULL $unversioned건"
  [[ $total =~ ^[1-9][0-9]*$ && $unversioned == "$total" ]]
}
check "그 가입을 포함해 document_version은 모두 NULL" consents_unversioned
ignored_unknown() { make_account probe >/dev/null && sed 's/"marketing":false/"marketing":false,"documentVersion":"v1"/; s/probe-/probe2-/; s/"nickname":"probe/"nickname":"prob2/' "$WORK/probe.signup" > "$WORK/probe2.signup" && { request POST /api/v1/members -H 'Content-Type: application/json' --data-binary "@$WORK/probe2.signup"; expect 201; }; }
check "이전 앱은 documentVersion 필드를 무시하고 201" ignored_unknown
stored_url_kept() { request GET /api/v1/members/me -H "@$WORK/keep.bearer"; expect 200 && [[ $(jq -r .profileImageUrl "$WORK/body") == "$(<"$WORK/keep.url")" ]]; }
check "이전 앱: 저장된 앱 전달 URL이 그대로 응답됨" stored_url_kept
check "이전 앱: 그 URL은 404 RESOURCE_NOT_FOUND(깨진 이미지)" image_is keep 404 RESOURCE_NOT_FOUND
check "이전 앱: 업로드 503" upload_fails_503 later
detach_later() { request DELETE /api/v1/members/me/profile-image -H "@$WORK/later.bearer"; expect 204; }
check "이전 앱: later 해제 204(저장 객체는 고아로 남음)" detach_later
check "caddy·mysql·redis·인증서 불변" eval 'fingerprint > "$WORK/rolled.fp" && cmp -s "$WORK/before.fp" "$WORK/rolled.fp"'

# ---------------------------------------------------------------- 9
step "9. 다시 전진"
cp "$WORK/prod.env.applied" prod.env
sed -i "s|^APP_IMAGE=.*|APP_IMAGE=$NEW_IMAGE|" prod.env
dc up -d --no-deps --pull never app 2>&1 | tail -n 1
must "새 앱 재배포 헬스 UP" wait_app
check "롤백 전 keep 이미지가 다시 200" image_is keep 200
signup_version_rejected() { sed 's/probe2-/probe3-/; s/"nickname":"prob2/"nickname":"prob3/' "$WORK/probe2.signup" > "$WORK/probe3.signup"; request POST /api/v1/members -H 'Content-Type: application/json' --data-binary "@$WORK/probe3.signup"; expect 400 TERMS_VERSION_MISMATCH; }
check "새 앱(승인 버전 미설정): documentVersion을 보낸 가입은 400 TERMS_VERSION_MISMATCH" signup_version_rejected

# ---------------------------------------------------------------- 10
step "10. DB 복원 연습(최후 수단, 일회용 스택에서만)"
dc stop app 2>&1 | tail -n 1
dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot -e "DROP DATABASE agrihungry; CREATE DATABASE agrihungry CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"' </dev/null
load_dump() { gunzip -c "$dump" | dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot agrihungry'; }
check "배포 전 덤프 적재" load_dump
cp "$backup_env" prod.env; chmod 600 prod.env
dc up -d --no-deps --pull never app 2>&1 | tail -n 1
must "복원한 DB로 이전 앱 헬스 UP(앱 계정 권한 유지)" wait_app
check "Flyway 이력 9개" test "$(flyway_versions | wc -w)" = 9
check "배포 전 회원 keep 로그인" login keep
lost() { request POST /api/v1/auth/login -H 'Content-Type: application/json' --data-binary "@$WORK/later.login"; expect 401; }
check "백업 뒤에 생긴 회원 later는 사라짐(복원의 데이터 손실)" lost

step "요약"
((FAILED == 0)) || { echo "scenario: 실패 항목이 있다."; exit 1; }
echo "scenario: 모든 항목 통과."
