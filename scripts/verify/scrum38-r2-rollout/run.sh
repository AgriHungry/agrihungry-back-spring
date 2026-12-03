#!/usr/bin/env bash
# SCRUM-38: R2 프로필 이미지 배포 절차의 격리 점검. GitHub-hosted runner(.github/workflows/scrum38-r2-rehearsal.yml)나
# 여유가 있는 개발 PC의 Docker에서 쓴다(Git Bash·Linux). 운영 호스트에서 실행하지 않는다.
#
# 격리: 이 실행의 접두어(REHEARSAL_PREFIX, 기본 s38pf-<pid>)가 붙은 컨테이너·볼륨·네트워크와 s38pf-* 이미지 태그만 만들고 끝에 그것만 지운다.
# 스택의 네트워크는 모두 internal이며 호스트 포트를 게시하지 않는다. R2는 같은 네트워크의 가짜 서버(fake_r2.py)다. 외부 접근은 이미지 빌드·pull 때만 있다.
# 점검 컨테이너에는 docker 소켓을 마운트한다(배포 호스트의 compose 명령을 그대로 쓰기 위해).
#
# 사용: bash scripts/verify/scrum38-r2-rollout/run.sh                                  # KEEP_IMAGES=1이면 앱 이미지를 남겨 다음 실행에서 다시 쓴다
#       REHEARSAL_PREFIX=s38pf-... bash scripts/verify/scrum38-r2-rollout/run.sh cleanup  # 중단된 실행이 남긴 그 접두어의 자원만 정리
# 종료 코드: 0 통과, 3 미실행(여유 메모리 부족), 124·137 시간 초과, 그 밖은 실패. 정리 후 자원이 남아도 실패다.
set -euo pipefail

OLD_SHA=${OLD_SHA:-b03d9658b52e58ad1f9c24ab424a38ab65929af4}   # 2026-12-04 보고된 운영 앱
NEW_SHA=${NEW_SHA:-632a69d6e0d51181b3e5df06d0bcb9bc0a4b780d}   # 배포 대상 dev
MIN_AVAILABLE_MIB=4096                                         # 스택 합계 한도(약 3GiB)와 이미지 빌드 여유
BUILD_TIMEOUT=${BUILD_TIMEOUT:-900}                            # 앱 이미지 하나의 빌드(초)
SCENARIO_TIMEOUT=${SCENARIO_TIMEOUT:-1500}                     # 시나리오 전체(초)

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$here/../../.."
export MSYS_NO_PATHCONV=1

log() { printf '%s\n' "$*"; }
die() { printf 'run: %s\n' "$*" >&2; exit 2; }

mode=${1:-run}
case $mode in
  run) ;;
  cleanup) [[ -n ${REHEARSAL_PREFIX:-} ]] || die "cleanup에는 REHEARSAL_PREFIX가 필요하다" ;;
  *) die "사용: bash run.sh [cleanup]" ;;
esac
P=${REHEARSAL_PREFIX:-s38pf-$$}
[[ $P =~ ^s38pf-[a-z0-9][a-z0-9-]*$ ]] || die "REHEARSAL_PREFIX는 s38pf-로 시작하는 소문자·숫자·'-'여야 한다"
[[ $BUILD_TIMEOUT =~ ^[1-9][0-9]*$ && $SCENARIO_TIMEOUT =~ ^[1-9][0-9]*$ ]] || die "시간 제한은 양의 정수(초)여야 한다"

OLD_IMAGE="s38pf-be:${OLD_SHA:0:12}"
NEW_IMAGE="s38pf-be:${NEW_SHA:0:12}"
TOOL_IMAGE=s38pf-tool:local
TOOL="$P-tool"
LABEL="label=com.docker.compose.project=$P"
STACK=""

# 접두어 $P의 자원만 지운다: 이 compose 프로젝트 라벨이 붙은 것과 이 스크립트가 직접 만든 이름. 남으면 1.
cleanup_resources() {
  local id name left
  docker info >/dev/null 2>&1 || { log "docker 데몬에 접속할 수 없어 정리를 확인하지 못했다($P)"; return 1; }
  for id in $(docker ps -aq --filter "$LABEL"); do docker rm -f -v "$id" >/dev/null; done
  for name in "$P-tool" "$P-restore" "$P-mem"; do
    if docker container inspect "$name" >/dev/null 2>&1; then docker rm -f -v "$name" >/dev/null; fi
  done
  for id in $(docker network ls -q --filter "$LABEL"); do docker network rm "$id" >/dev/null; done
  if docker network inspect "$P-tool" >/dev/null 2>&1; then docker network rm "$P-tool" >/dev/null; fi
  for id in $(docker volume ls -q --filter "$LABEL"); do docker volume rm "$id" >/dev/null; done
  if docker volume inspect "$P-stack" >/dev/null 2>&1; then docker volume rm "$P-stack" >/dev/null; fi
  if [[ ${KEEP_IMAGES:-0} != 1 ]]; then
    for name in "$OLD_IMAGE" "$NEW_IMAGE" "$TOOL_IMAGE"; do
      if docker image inspect "$name" >/dev/null 2>&1; then docker image rm "$name" >/dev/null || log "이미지를 지우지 못했다: $name"; fi
    done
  fi
  left=$({
    docker ps -aq --filter "$LABEL"
    docker network ls -q --filter "$LABEL"
    docker volume ls -q --filter "$LABEL"
    for name in "$P-tool" "$P-restore" "$P-mem"; do if docker container inspect "$name" >/dev/null 2>&1; then echo "$name"; fi; done
    if docker network inspect "$P-tool" >/dev/null 2>&1; then echo "$P-tool"; fi
    if docker volume inspect "$P-stack" >/dev/null 2>&1; then echo "$P-stack"; fi
  } | grep -c . || true)
  log "남은 컨테이너·볼륨·네트워크($P): $left"
  [[ $left == 0 ]]
}

if [[ $mode == cleanup ]]; then
  cleanup_resources || { log "정리 실패($P)"; exit 1; }
  exit 0
fi

# meminfo(stdin)의 MemAvailable(없으면 MemFree: Git Bash)을 MiB로. 부족하면 아무것도 더 하지 않고 "미실행"(3)으로 끝낸다.
require_memory() { # 설명
  local mib
  mib=$(awk '/^MemAvailable:/ { a = $2 } /^MemFree:/ { f = $2 } END { v = (a != "") ? a : f; if (v == "") exit 1; printf "%d", v / 1024 }') \
    || die "$1의 여유 메모리를 읽지 못했다"
  if ((mib < MIN_AVAILABLE_MIB)); then
    log "점검 결과: 미실행 — $1 여유 메모리 ${mib}MiB < ${MIN_AVAILABLE_MIB}MiB"
    exit 3
  fi
  log "$1 여유 메모리 ${mib}MiB"
}
daemon_meminfo() { docker run --rm --name "$P-mem" --network none "$TOOL_IMAGE" cat /proc/meminfo; }

require_commit() { # 이름, 40자 SHA
  [[ $2 =~ ^[0-9a-f]{40}$ ]] || die "$1는 40자 커밋 SHA여야 한다"
  [[ $(git rev-parse --verify --quiet "$2^{commit}" || true) == "$2" ]] || die "$1 커밋이 저장소에 없다(전체 이력 필요): $2"
}

# 실패 증거: 호스트에서 보는 컨테이너 상태와, 점검 컨테이너가 가짜 비밀 값을 가린 로그
diagnose() {
  local id
  log "== 실패 증거($P)"
  [[ ! -r /proc/meminfo ]] || grep -E '^(MemTotal|MemAvailable|MemFree|SwapTotal|SwapFree):' /proc/meminfo
  for id in $(docker ps -aq --filter "$LABEL") "$P-restore"; do
    docker inspect -f '{{.Name}} status={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} restarts={{.RestartCount}}' "$id" 2>/dev/null
  done
  if [[ -n $STACK ]] && docker container inspect "$TOOL" >/dev/null 2>&1; then
    timeout -k 10 120 docker exec "$TOOL" bash "$STACK/tools/diagnose.sh" || log "컨테이너 로그를 수집하지 못했다"
  fi
}

finish() {
  local rc=$?
  set +e
  if ((rc != 0 && rc != 3)); then diagnose; fi
  log "== 정리($P)"
  if ! cleanup_resources; then
    log "정리 실패: 위 접두어의 자원을 확인한다"
    ((rc != 0 && rc != 3)) || rc=1
  fi
  case $rc in
    0) log "점검 결과: 통과 (OLD=$OLD_SHA NEW=$NEW_SHA)" ;;
    3) log "점검 결과: 미실행(통과 아님)" ;;
    124 | 137) log "점검 결과: 실패 — 시간 초과(종료 코드 $rc)" ;;
    *) log "점검 결과: 실패(종료 코드 $rc)" ;;
  esac
  exit "$rc"
}

require_commit OLD_SHA "$OLD_SHA"
require_commit NEW_SHA "$NEW_SHA"
[[ $OLD_SHA != "$NEW_SHA" ]] || die "OLD_SHA와 NEW_SHA가 같다"
log "OLD=$OLD_SHA"
log "NEW=$NEW_SHA"
log "점검 스크립트=$(git rev-parse HEAD)$([[ -z $(git status --porcelain -- deploy scripts/verify) ]] || echo ' + 미커밋 변경')"
[[ ! -r /proc/meminfo ]] || require_memory "이 셸의 호스트" < /proc/meminfo
docker info >/dev/null 2>&1 || die "docker 데몬에 접속할 수 없다"

trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

tar -C "$here" -cf - tool.Dockerfile | timeout -k 30 "$BUILD_TIMEOUT" docker build -q --tag "$TOOL_IMAGE" -f tool.Dockerfile -
meminfo=$(daemon_meminfo)
require_memory "Docker 데몬(빌드 전)" <<<"$meminfo"

build() { # SHA, 태그
  if [[ $(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$2" 2>/dev/null || true) == "$1" ]]; then
    log "이미지 재사용: $2"
    return
  fi
  log "== 빌드 $2 ($1, git archive의 추적 파일만)"
  git -c core.autocrlf=false archive --format=tar "$1" | timeout -k 30 "$BUILD_TIMEOUT" docker build --label "org.opencontainers.image.revision=$1" --tag "$2" -
}
build "$OLD_SHA" "$OLD_IMAGE"
build "$NEW_SHA" "$NEW_IMAGE"
for image in mysql:8.4 redis:7.4 caddy:2.11.9 python:3.13-slim; do
  docker image inspect "$image" >/dev/null 2>&1 || timeout -k 30 600 docker pull -q "$image"
  log "$image = $(docker image inspect -f '{{if .RepoDigests}}{{index .RepoDigests 0}}{{else}}{{.Id}}{{end}}' "$image")"
done
meminfo=$(daemon_meminfo)
require_memory "Docker 데몬(스택 기동 전)" <<<"$meminfo"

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
tar -C "$here" -cf - diagnose.sh | in_tool tar -x --no-same-owner -C "$STACK/tools"
tar -C "$here" -cf - compose.test.yaml scenario.sh | in_tool tar -x --no-same-owner -C "$STACK/deploy"
in_tool mkdir -p "$STACK/deploy/fake-r2" "$STACK/deploy/trust"
tar -C "$here" -cf - fake_r2.py | in_tool tar -x --no-same-owner -C "$STACK/deploy/fake-r2"

# 가짜 비밀·인증서·prod.env(운영 커밋의 예시 파일 기준)
docker exec -i -e "NEW_IMAGE_REF=$NEW_IMAGE" "$TOOL" bash -s <<'SETUP'
set -euo pipefail
umask 077
cd "$STACK/deploy"
sed -i 's|-f compose.https.yaml|-f compose.https.yaml -f compose.test.yaml|' dc.sh
grep -q -- '-f compose.test.yaml' dc.sh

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
tar -C "$here" -cf - run.sh scenario.sh diagnose.sh | in_tool tar -x --no-same-owner -C /tmp
in_tool shellcheck -S warning /tmp/run.sh /tmp/scenario.sh /tmp/diagnose.sh

log "== 시나리오(최대 ${SCENARIO_TIMEOUT}초)"
docker exec "$TOOL" timeout -k 30 "$SCENARIO_TIMEOUT" bash "$STACK/deploy/scenario.sh"
