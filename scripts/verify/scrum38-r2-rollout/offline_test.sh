#!/usr/bin/env bash
# SCRUM-38: image-env.sh와 smoke-profile-image.sh의 컨테이너 없는 시험(Git Bash·Linux). Docker 데몬·DB·R2에 접속하지 않는다.
#   - image-env.sh: 가짜 비밀로 거부·적용·재적용·점검. 컨테이너 점검은 dc.sh 대역.
#   - compose 해석: 적용한 prod.env의 이미지 설정이 app 서비스 환경에 들어가는지(`docker compose config`, 데몬 불필요. docker가 없으면 건너뜀).
#   - smoke-profile-image.sh: 가짜 HTTPS API(fake_api.py)에 대해 통과 1건과 결함 3건.
#   - run.sh의 인자 거부·정리 실패 보고와 diagnose.sh의 비밀 가림: docker 대역.
# 실제 앱·compose 기동·R2는 확인하지 않는다(그 범위는 run.sh).
set -euo pipefail
umask 077

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd "$here/../../.." && pwd)
work=$(mktemp -d)
server_pid=""
trap '[[ -z $server_pid ]] || kill "$server_pid" 2>/dev/null; rm -rf "$work"' EXIT

failed=0
check() { local name=$1; shift; if "$@"; then echo "PASS  $name"; else echo "FAIL  $name"; failed=1; fi; }
# Windows의 python3는 실행되지 않는 스토어 대역일 수 있어, 실제로 도는 것을 고른다.
python=""
for candidate in python3 python; do
  if "$candidate" -c 'pass' >/dev/null 2>&1; then python=$(command -v "$candidate"); break; fi
done
[[ -n $python ]] || { echo "python이 필요하다." >&2; exit 2; }

# Git Bash(NTFS)는 chmod를 반영하지 않는다. 그런 곳에서만 stat을 대역으로 바꾼다: 이름에 mode644가 든 파일만 644, 나머지는 600.
: > "$work/mode-probe"; chmod 600 "$work/mode-probe"; mode600=$(command stat -c %a "$work/mode-probe")
chmod 644 "$work/mode-probe"; mode644=$(command stat -c %a "$work/mode-probe")
if [[ "$mode600 $mode644" != "600 644" ]]; then
  echo "참고: 이 파일 시스템은 권한 비트를 지원하지 않아 stat을 대역으로 쓴다(실제 권한 판정은 시험하지 않음)."
  stat() { if [[ $1 == -c && $2 == %a ]]; then if [[ $3 == *mode644* ]]; then echo 644; else echo 600; fi; else command stat "$@"; fi; }
  export -f stat
fi

# ---------------------------------------------------------------- image-env.sh
deploy="$work/deploy"
mkdir -p "$deploy/secrets"
cp "$repo/deploy/compose.prod.yaml" "$repo/deploy/compose.https.yaml" "$repo/deploy/Caddyfile" "$deploy/"
# 운영 커밋(b03d965)의 prod.env에는 IMAGE_DELIVERY_BASE_URL 줄이 없다. 같은 모양으로 만든다.
grep -v '^IMAGE_DELIVERY_BASE_URL=' "$repo/deploy/prod.env.example" | tr -d '\r' > "$deploy/prod.env"
for kv in APP_IMAGE=agrihungry-be:b03d9658b52e APP_MEM_LIMIT=768m MYSQL_MEM_LIMIT=1g REDIS_MEM_LIMIT=256m CADDY_MEM_LIMIT=128m \
  MYSQL_INNODB_BUFFER_POOL_SIZE=256M REDIS_MAXMEMORY=128mb DB_PASSWORD=fakedb REDIS_PASSWORD=fakeredis JWT_SECRET=ZmFrZWZha2VmYWtlZmFrZWZha2VmYWtlZmFrZWZha2U=; do
  sed -i "s|^${kv%%=*}=.*|$kv|" "$deploy/prod.env"
done
chmod 600 "$deploy/prod.env"
cat > "$deploy/dc.sh" <<'STUB'
#!/usr/bin/env bash
# 시험 대역: `exec -T app <명령>`을 prod.env의 값만 가진 로컬 프로세스로 실행한다.
cd "$(dirname "${BASH_SOURCE[0]}")"
shift 3
vars=()
while IFS= read -r line; do [[ $line =~ ^[A-Z][A-Z0-9_]*= ]] && vars+=("$line"); done < prod.env
exec env -i "PATH=$PATH" "${vars[@]}" "$@"
STUB

access=$(openssl rand -hex 16); secret=$(openssl rand -hex 32); account=$(openssl rand -hex 16)
cred="$work/r2.cred"
printf '\xef\xbb\xbf# R2\r\nR2_ACCOUNT_ID=%s\r\nR2_ACCESS_KEY_ID=%s\r\nR2_SECRET_ACCESS_KEY=%s\r\n' "$account" "$access" "$secret" > "$cred"
chmod 600 "$cred"
image_env() { DEPLOY_DIR="$deploy" bash "$repo/deploy/image-env.sh" "$@" > "$work/out" 2>&1; }
no_secret() { ! grep -qF -e "$secret" -e "$access" -e "$account" "$work/out"; }
sha() { sha256sum "$deploy/prod.env" | cut -d' ' -f1; }
accepted() { image_env "$@" || { cat "$work/out"; return 1; }; no_secret; }
rejected() { if image_env "$@"; then return 1; fi; no_secret; }
reason() { grep -qF "$1" "$work/out"; }

original=$(sha)
cp "$cred" "$work/mode644.cred"; chmod 644 "$work/mode644.cred"
check "자격 파일 권한 644 거부" rejected apply "$work/mode644.cred"
check "  사유: 권한" reason "권한이 600 또는 400"
printf 'R2_ACCOUNT_ID=%s\nR2_ACCESS_KEY_ID=%s\n' "$account" "$access" > "$work/partial.cred"
check "Secret 누락 거부" rejected apply "$work/partial.cred"
check "  사유: R2_SECRET_ACCESS_KEY" reason "R2_SECRET_ACCESS_KEY 가 없거나"
printf '%s\n' "$secret" > "$work/pasted.cred"
check "비밀만 붙여 넣은 파일 거부(내용 미출력)" rejected apply "$work/pasted.cred"
printf 'R2_ACCOUNT_ID=%s\nR2_ACCESS_KEY_ID=%s\nR2_SECRET_ACCESS_KEY="%s"\n' "$account" "$access" "$secret" > "$work/quoted.cred"
check "따옴표 붙은 값 거부" rejected apply "$work/quoted.cred"
for bad in 'has space' 'has$dollar' 'has#hash' 'has\backslash'; do
  printf 'R2_ACCOUNT_ID=%s\nR2_ACCESS_KEY_ID=%s\nR2_SECRET_ACCESS_KEY=%s\n' "$account" "$access" "$bad" > "$work/char.cred"
  check "허용하지 않는 문자 거부: $bad" rejected apply "$work/char.cred"
done
printf 'R2_ACCOUNT_ID=short\nR2_ACCESS_KEY_ID=%s\nR2_SECRET_ACCESS_KEY=%s\n' "$access" "$secret" > "$work/account.cred"
check "계정 ID 형식 거부" rejected apply "$work/account.cred"
check "적용 전 prod.env(none)는 check 실패" rejected check
check "거부 뒤 prod.env 불변, 백업 없음" test "$(sha) $(find "$deploy/secrets" -type f | wc -l | tr -d ' ')" = "$original 0"

check "apply 성공, 출력에 비밀 없음" accepted apply "$cred"
backup=$(find "$deploy/secrets" -name 'prod.env.before-image-*' | head -n 1)
check "백업 = 원본" test "$(sha256sum "$backup" | cut -d' ' -f1)" = "$original"
others() { grep -Ev '^(IMAGE_STORAGE|POST_IMAGE_STORAGE|IMAGE_DELIVERY_BASE_URL|COMMUNITY_IMAGE_BASE_URL|R2_[A-Z_]+)=' "$1"; }
check "이미지 키 밖의 줄 불변" cmp -s <(others "$backup") <(others "$deploy/prod.env")
exact() { [[ $(grep -c "^$1=" "$deploy/prod.env") == 1 ]] && grep -qxF "$1=$2" "$deploy/prod.env"; }
applied() {
  exact IMAGE_STORAGE r2 && exact POST_IMAGE_STORAGE none && exact R2_BUCKET agrimate-asset \
    && exact IMAGE_DELIVERY_BASE_URL https://api.agrimate.site && exact COMMUNITY_IMAGE_BASE_URL "" && exact R2_ENDPOINT "" \
    && exact R2_ACCOUNT_ID "$account" && exact R2_ACCESS_KEY_ID "$access" && exact R2_SECRET_ACCESS_KEY "$secret"
}
check "BOM·CRLF 자격 파일의 값이 정확히 한 줄씩 들어감" applied
cp "$deploy/prod.env" "$work/applied.env"
sleep 1
check "다시 apply 성공" accepted apply "$cred"
check "재적용 결과 동일" cmp -s "$deploy/prod.env" "$work/applied.env"
check "원본 백업은 남음" test "$(sha256sum "$backup" | cut -d' ' -f1)" = "$original"
check "check-container 통과(대역)" accepted check-container
for line in 'COMMUNITY_IMAGE_BASE_URL=https://old.example.invalid' 'APP_IMAGE_STORAGE=none' 'IMAGE_STORAGE=none' 'R2_SECRET_ACCESS_KEY='; do
  cp "$work/applied.env" "$deploy/prod.env"; printf '%s\n' "$line" >> "$deploy/prod.env"
  check "check 실패: 추가 줄 ${line%%=*}" rejected check
done
# SCRUM-82: APP_COMMUNITY_ITEMSOURCE=price-catalog 한 줄만 허용한다. 다른 값·중복·다른 APP_COMMUNITY* 키는 거부한다.
cp "$work/applied.env" "$deploy/prod.env"; printf 'APP_COMMUNITY_ITEMSOURCE=price-catalog
' >> "$deploy/prod.env"
check "check 통과: APP_COMMUNITY_ITEMSOURCE=price-catalog 한 줄(CRLF)" accepted check
check "  사유 줄 출력" reason "PASS  APP_COMMUNITY_ITEMSOURCE=price-catalog"
cp "$deploy/prod.env" "$work/itemsource.env"
sleep 1
check "apply는 허용된 한 줄을 지우지 않는다" accepted apply "$cred"
check "  그 줄이 그대로 한 줄 남음" test "$(grep -c '^APP_COMMUNITY_ITEMSOURCE=price-catalog' "$deploy/prod.env")" = 1
for line in 'APP_COMMUNITY_ITEMSOURCE=config' 'APP_COMMUNITY_ITEMSOURCE=' 'APP_COMMUNITY_ITEMSOURCE=Price-Catalog' 'APP_COMMUNITY_ITEMSOURCE=price-catalog'   'APP_COMMUNITY_ITEM_SOURCE=price-catalog' 'APP_COMMUNITY_ITEMS_0_ID=1' 'APP_COMMUNITY_IMAGEBASEURL=https://old.example.invalid'; do
  cp "$work/applied.env" "$deploy/prod.env"
  # 마지막 경우만 허용 줄이 이미 있는 상태에서 같은 줄을 한 번 더 둔다(중복 거부).
  [[ $line != APP_COMMUNITY_ITEMSOURCE=price-catalog ]] || printf 'APP_COMMUNITY_ITEMSOURCE=price-catalog
' >> "$deploy/prod.env"
  printf '%s
' "$line" >> "$deploy/prod.env"
  check "check 실패: 추가 줄 $line" rejected check
done
cp "$work/applied.env" "$deploy/prod.env"; printf 'APP_COMMUNITY_ITEMSOURCE=price-catalog
APP_COMMUNITY_ITEMS_0_ID=1
' >> "$deploy/prod.env"
check "허용 줄이 있어도 다른 APP_COMMUNITY* 키는 거부, 사유에 그 키만" rejected check
check "  사유: APP_COMMUNITY_ITEMS_0_ID" reason "지워야 하는 키: APP_COMMUNITY_ITEMS_0_ID"
cp "$work/applied.env" "$deploy/prod.env"; printf 'APP_COMMUNITY_ITEMSOURCE=price-catalog
' >> "$deploy/prod.env"; cp "$deploy/prod.env" "$work/itemsource.env"
cp "$work/applied.env" "$deploy/prod.env"
cp "$work/applied.env" "$deploy/prod.env"; sed -i 's|^R2_SECRET_ACCESS_KEY=.*|R2_SECRET_ACCESS_KEY=|' "$deploy/prod.env"
check "check-container 실패: secret 빈 값" rejected check-container
cp "$work/applied.env" "$deploy/prod.env"

# ---------------------------------------------------------------- compose 해석
if command -v docker >/dev/null && docker compose version >/dev/null 2>&1; then
  : > "$deploy/secrets/mysql_root_password"; : > "$deploy/secrets/mysql_backup_password"
  passthrough() {
    (cd "$deploy" && docker compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml config --format json) \
      | ACCESS="$access" SECRET="$secret" ACCOUNT="$account" "$python" -c '
import json, os, sys
env = json.load(sys.stdin)["services"]["app"]["environment"]
want = {"IMAGE_STORAGE": "r2", "POST_IMAGE_STORAGE": "none", "R2_BUCKET": "agrimate-asset",
        "IMAGE_DELIVERY_BASE_URL": "https://api.agrimate.site", "COMMUNITY_IMAGE_BASE_URL": "",
        "R2_ACCOUNT_ID": os.environ["ACCOUNT"], "R2_ACCESS_KEY_ID": os.environ["ACCESS"],
        "R2_SECRET_ACCESS_KEY": os.environ["SECRET"], "AUTH_TRUSTED_PROXIES": "10.213.80.2/32"}
bad = [key for key, value in want.items() if env.get(key) != value]
print("      불일치 키:", bad) if bad else None
sys.exit(bool(bad))'
  }
  check "compose 해석: app 환경에 이미지 설정이 그대로 전달됨(값 미출력)" passthrough
  itemsource_passthrough() {
    cp "$work/itemsource.env" "$deploy/prod.env"
    (cd "$deploy" && docker compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml config --format json)       | "$python" -c '
import json, sys
env = json.load(sys.stdin)["services"]["app"]["environment"]
sys.exit(env.get("APP_COMMUNITY_ITEMSOURCE") != "price-catalog")'
    local status=$?
    cp "$work/applied.env" "$deploy/prod.env"
    return $status
  }
  check "compose 해석: APP_COMMUNITY_ITEMSOURCE=price-catalog가 app 환경에 전달됨" itemsource_passthrough
else
  echo "건너뜀: docker compose가 없어 compose 해석을 확인하지 않았다."
fi

# ---------------------------------------------------------------- smoke-profile-image.sh
mkdir "$work/bin"
if ! command -v jq >/dev/null; then
  echo "참고: jq가 없어 jq_shim.py를 쓴다."
  printf '#!/usr/bin/env bash\nexec "%s" "%s" "$@"\n' "$python" "$here/jq_shim.py" > "$work/bin/jq"
  chmod +x "$work/bin/jq"
fi
(cd "$work" && printf '[req]\ndistinguished_name=dn\nx509_extensions=ext\n[dn]\n[ext]\nsubjectAltName=DNS:localhost\nbasicConstraints=CA:TRUE\n' > tls.cnf \
  && MSYS_NO_PATHCONV=1 openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=localhost -config tls.cnf -keyout tls.key -out tls.crt 2>/dev/null)
if curl -V | grep -qi schannel; then
  echo "참고: curl이 Schannel이라 시험 인증서를 --cacert로 넘기는 대역을 쓴다."
  printf '#!/usr/bin/env bash\nexec "%s" --cacert "%s" --ssl-no-revoke "$@"\n' "$(command -v curl)" "$work/tls.crt" > "$work/bin/curl"
  chmod +x "$work/bin/curl"
fi
smoke() { # FAULT
  (cd "$work" && FAULT=$1 exec "$python" -u "$here/fake_api.py" tls.crt tls.key) > "$work/api.log" 2>&1 &
  server_pid=$!
  local _ port=""
  for _ in $(seq 100); do port=$(head -n 1 "$work/api.log" | tr -d '\r'); [[ $port =~ ^[0-9]+$ ]] && break; sleep 0.1; done
  local rc=0
  (cd "$work" && PATH="$work/bin:$PATH" CURL_CA_BUNDLE="$work/tls.crt" \
    bash "$repo/deploy/smoke-profile-image.sh" "https://localhost:$port" https://app.offline.test) > "$work/smoke.log" 2>&1 || rc=$?
  kill "$server_pid" 2>/dev/null; wait "$server_pid" 2>/dev/null || true; server_pid=""
  return "$rc"
}
passes() { smoke "" || { cat "$work/smoke.log"; return 1; }; grep -q '모든 항목 통과' "$work/smoke.log" && ! grep -qE 'fake\.access\.token|refresh_token=' "$work/smoke.log"; }
catches() { # FAULT, 기대하는 FAIL 줄
  if smoke "$1"; then return 1; fi
  grep -qF "FAIL  $2" "$work/smoke.log" || { cat "$work/smoke.log"; return 1; }
}
check "smoke-profile-image.sh: 정상 흐름 통과, 토큰·쿠키 미출력" passes
check "결함 검출: 업로드 503" catches upload503 "업로드 200"
check "결함 검출: 교체 뒤 이전 URL이 계속 200" catches stale "교체 뒤 이전 URL 404"
detached_after_failure() { grep -q '정리: 남아 있던 합성 프로필 이미지를 해제했다' "$work/smoke.log" && grep -q DETACHED "$work/api.log"; }
check "  실패해도 남은 이미지를 해제" detached_after_failure
check "결함 검출: 다른 바이트" catches corrupt "표시: 인증 없이 200"

# ---------------------------------------------------------------- run.sh 보호 장치·diagnose.sh (docker 대역)
mkdir "$work/stub"
cat > "$work/stub/docker" <<'STUB'
#!/usr/bin/env bash
# 시험 대역: FAKE_LOG가 없으면 모든 호출이 실패(데몬 접속 불가)한다. 있으면 컨테이너 하나와 그 로그를 흉내 낸다.
[[ -n ${FAKE_LOG:-} ]] || exit 1
case $1 in
  ps) echo s38pf-offline-app-1 ;;
  logs) cat "$FAKE_LOG" ;;
esac
STUB
chmod +x "$work/stub/docker"
runner() { PATH="$work/stub:$PATH" bash "$here/run.sh" "$@" > "$work/out" 2>&1; }
refuses() { # 기대하는 문구, 접두어(빈 값이면 미지정), run.sh 인자...
  local reason=$1 prefix=$2; shift 2
  if REHEARSAL_PREFIX=$prefix runner "$@"; then return 1; fi
  grep -qF -- "$reason" "$work/out" || { cat "$work/out"; return 1; }
}
check "run.sh cleanup은 접두어 없이는 거부" refuses "REHEARSAL_PREFIX가 필요" "" cleanup
check "run.sh는 s38pf- 밖의 접두어 거부" refuses "s38pf-로 시작" "agrihungry" cleanup
check "docker에 접속할 수 없으면 정리를 성공으로 보고하지 않음" refuses "정리를 확인하지 못했다" "s38pf-offline" cleanup

stack="$work/stack"
mkdir -p "$stack/deploy/secrets"
db=$(openssl rand -hex 24); root=$(openssl rand -hex 24)
printf 'DB_PASSWORD=%s
' "$db" > "$stack/deploy/prod.env"
printf '%s
' "$root" > "$stack/deploy/secrets/mysql_root_password"
cp "$cred" "$stack/r2.cred"
printf 'a %s b %s
c %s %s %s
Authorization: Bearer eyJhbGciOi.eyJzdWIiOi.c2lnbmF0dXJl
Cookie: refresh_token=abc.def; Path=/
kept-line
'   "$db" "$root" "$secret" "$access" "$account" > "$work/fake.log"
diagnose() { PATH="$work/stub:$PATH" FAKE_LOG="$work/fake.log" STACK="$1" COMPOSE_PROJECT_NAME=s38pf-offline bash "$here/diagnose.sh" > "$work/out" 2>&1; }
redacts() {
  diagnose "$stack" || { cat "$work/out"; return 1; }
  grep -qx 'kept-line' "$work/out" && ! grep -qF -e "$db" -e "$root" -e "$secret" -e "$access" -e "$account" -e eyJhbGciOi -e 'abc.def' "$work/out"
}
check "diagnose.sh: 가짜 비밀·토큰·refresh 쿠키를 가리고 나머지 로그는 출력" redacts
silent_without_secrets() { if diagnose "$work/no-stack"; then return 1; fi; ! grep -qF -e kept-line -e "$db" "$work/out"; }
check "diagnose.sh: 가릴 값을 모르면 로그를 출력하지 않음" silent_without_secrets

((failed == 0)) || { echo "offline_test: 실패 항목이 있다." >&2; exit 1; }
echo "offline_test: 모든 항목 통과."
