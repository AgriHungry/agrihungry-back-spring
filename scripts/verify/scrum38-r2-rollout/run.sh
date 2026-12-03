#!/usr/bin/env bash
# SCRUM-38: R2 프로필 이미지 배포 절차의 로컬 격리 점검. 개발 PC의 Docker에서만 쓴다(Git Bash·Linux). 운영 호스트에서 실행하지 않는다.
#
# 격리: 이 실행의 접두어(s38pf-<pid>)가 붙은 컨테이너·볼륨·네트워크·이미지 태그만 만들고 끝에 그것만 지운다. 스택의 네트워크는 모두 internal이며
# 호스트 포트를 게시하지 않는다. R2는 같은 네트워크의 가짜 서버(fake_r2.py)다. 외부 접근은 이미지 빌드·pull 때만 있다.
# 점검 컨테이너에는 docker 소켓을 마운트한다(배포 호스트의 compose 명령을 그대로 쓰기 위해).
# 사용: bash scripts/verify/scrum38-r2-rollout/run.sh        # KEEP_IMAGES=1이면 앱 이미지를 남겨 다음 실행에서 다시 쓴다
set -euo pipefail

OLD_SHA=${OLD_SHA:-b03d9658b52e58ad1f9c24ab424a38ab65929af4}   # 2026-12-04 보고된 운영 앱
NEW_SHA=${NEW_SHA:-632a69d6e0d51181b3e5df06d0bcb9bc0a4b780d}   # 배포 대상 dev
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$here/../../.."
export MSYS_NO_PATHCONV=1

P="s38pf-$$"
OLD_IMAGE="s38pf-be:${OLD_SHA:0:12}"
NEW_IMAGE="s38pf-be:${NEW_SHA:0:12}"
TOOL_IMAGE=s38pf-tool:local
TOOL="$P-tool"
STACK=""
log() { printf '%s\n' "$*"; }

cleanup() {
  local rc=$?
  set +e
  log "== 정리($P)"
  if [[ -n $STACK ]] && docker inspect "$TOOL" >/dev/null 2>&1; then
    docker network disconnect "${P}_edge" "$TOOL" >/dev/null 2>&1
    docker rm -f -v "${P}-restore" >/dev/null 2>&1
    docker exec "$TOOL" bash -c 'cd "$STACK/deploy" 2>/dev/null && bash dc.sh down -v --remove-orphans' >/dev/null 2>&1
  fi
  docker rm -f -v "$TOOL" >/dev/null 2>&1
  docker network rm "$P-tool" >/dev/null 2>&1
  docker volume rm "$P-stack" >/dev/null 2>&1
  if [[ ${KEEP_IMAGES:-0} != 1 ]]; then docker image rm "$OLD_IMAGE" "$NEW_IMAGE" "$TOOL_IMAGE" >/dev/null 2>&1; fi
  local left
  left=$({ docker ps -aq --filter "name=$P"; docker volume ls -q --filter "name=$P"; docker network ls -q --filter "name=$P"; } | grep -c .)
  log "남은 컨테이너·볼륨·네트워크($P): $left"
  exit "$rc"
}
trap cleanup EXIT

build() { # SHA, 태그
  if docker image inspect "$2" >/dev/null 2>&1; then log "이미지 재사용: $2"; return; fi
  log "== 빌드 $2 ($1, git archive의 추적 파일만)"
  git -c core.autocrlf=false archive --format=tar "$1" | docker build -q --label "org.opencontainers.image.revision=$1" --tag "$2" -
}
build "$OLD_SHA" "$OLD_IMAGE"
build "$NEW_SHA" "$NEW_IMAGE"
tar -C "$here" -cf - tool.Dockerfile | docker build -q --tag "$TOOL_IMAGE" -f tool.Dockerfile -
for image in mysql:8.4 redis:7.4 caddy:2.11.9 python:3.13-slim; do
  docker image inspect "$image" >/dev/null 2>&1 || docker pull -q "$image"
done

docker volume create "$P-stack" >/dev/null
# 볼륨의 데몬 쪽 경로에 같은 경로로 마운트해, compose의 상대 경로 바인드가 데몬에서도 같은 파일을 가리키게 한다.
STACK=$(docker volume inspect -f '{{.Mountpoint}}' "$P-stack")
docker network create --internal "$P-tool" >/dev/null
docker run -d --name "$TOOL" --network "$P-tool" -v "$P-stack:$STACK" -v /var/run/docker.sock:/var/run/docker.sock \
  -e "STACK=$STACK" -e "COMPOSE_PROJECT_NAME=$P" -e "OLD_IMAGE=$OLD_IMAGE" -e "NEW_IMAGE=$NEW_IMAGE" -e "TOOL_CONTAINER=$TOOL" \
  "$TOOL_IMAGE" sleep 10800 >/dev/null

in_tool() { docker exec -i "$TOOL" "$@"; }
in_tool mkdir -p "$STACK/new-deploy" "$STACK/tools" "$STACK/deploy"
git -c core.autocrlf=false archive --format=tar "$OLD_SHA:deploy" | in_tool tar -x -C "$STACK/deploy"
git -c core.autocrlf=false archive --format=tar "$NEW_SHA:deploy" | in_tool tar -x -C "$STACK/new-deploy"
# 점검 대상 스크립트는 작업 트리의 것
tar -C deploy -cf - image-env.sh smoke-profile-image.sh | in_tool tar -x --no-same-owner -C "$STACK/tools"
tar -C "$here" -cf - compose.test.yaml scenario.sh | in_tool tar -x --no-same-owner -C "$STACK/deploy"
in_tool mkdir -p "$STACK/deploy/fake-r2" "$STACK/deploy/trust"
tar -C "$here" -cf - fake_r2.py | in_tool tar -x --no-same-owner -C "$STACK/deploy/fake-r2"

# 가짜 비밀·인증서·prod.env(운영 커밋의 예시 파일 기준)
docker exec -i -e "NEW_IMAGE_REF=$NEW_IMAGE" "$TOOL" bash -s <<'SETUP'
set -euo pipefail
umask 077
cd "$STACK/deploy"
sed -i 's|-f compose.https.yaml|-f compose.https.yaml -f compose.test.yaml|' dc.sh

openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=s38pf-fake-ca -keyout trust/ca.key -out trust/ca.crt 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj /CN=fake-r2 -keyout fake-r2/server.key -out trust/server.csr 2>/dev/null
printf 'subjectAltName=DNS:fake-r2\nextendedKeyUsage=serverAuth\n' > trust/ext
openssl x509 -req -in trust/server.csr -CA trust/ca.crt -CAkey trust/ca.key -CAcreateserial -days 2 -extfile trust/ext -out fake-r2/server.crt 2>/dev/null
docker run --rm --network none --user 0 --entrypoint keytool -v "$STACK/deploy/trust:/t" "$NEW_IMAGE_REF" \
  -importcert -noprompt -alias fake -file /t/ca.crt -keystore /t/trust.p12 -storetype PKCS12 -storepass changeit >/dev/null 2>&1
chmod 755 trust fake-r2
chmod 644 trust/trust.p12 fake-r2/*

declare -A v=(
  [APP_IMAGE]=$OLD_IMAGE [APP_MEM_LIMIT]=768m [MYSQL_MEM_LIMIT]=1g [REDIS_MEM_LIMIT]=256m [CADDY_MEM_LIMIT]=128m
  [MYSQL_INNODB_BUFFER_POOL_SIZE]=256M [REDIS_MAXMEMORY]=128mb [API_SITE_ADDRESS]=api.preflight.internal
  [CORS_ALLOWED_ORIGINS]=https://app.preflight.internal
  [DB_PASSWORD]=$(openssl rand -hex 24) [REDIS_PASSWORD]=$(openssl rand -hex 24) [JWT_SECRET]=$(openssl rand -base64 32)
)
: > prod.env
while IFS= read -r line || [[ -n $line ]]; do
  if [[ $line =~ ^([A-Z][A-Z0-9_]*)= ]] && [[ -v v[${BASH_REMATCH[1]}] ]]; then printf '%s=%s\n' "${BASH_REMATCH[1]}" "${v[${BASH_REMATCH[1]}]}"
  else printf '%s\n' "$line"; fi >> prod.env
done < prod.env.example
printf 'FAKE_ACCESS_KEY=not-yet-set\n' >> prod.env
chmod 600 prod.env
mkdir -m 700 secrets
openssl rand -hex 24 > secrets/mysql_root_password
openssl rand -hex 24 > secrets/mysql_backup_password
chmod 400 secrets/mysql_root_password
chown 999:999 secrets/mysql_root_password
bash dc.sh config --quiet
SETUP

log "== 정적 검사(bash -n, shellcheck)"
in_tool bash -c 'cd "$STACK" && bash -n tools/*.sh deploy/scenario.sh && shellcheck tools/image-env.sh tools/smoke-profile-image.sh'
tar -C "$here" -cf - run.sh scenario.sh | in_tool tar -x --no-same-owner -C /tmp
in_tool shellcheck -S warning /tmp/run.sh /tmp/scenario.sh

log "== 시나리오"
in_tool bash "$STACK/deploy/scenario.sh"
