#!/usr/bin/env bash
# SCRUM-52: GitHub-hosted runner 전용 배포 스택 점검. 로컬·운영 호스트에서 실행하지 않는다.
# (.github/workflows/deploy-stack-check.yml이 단계별로 호출한다.)
#
# 하는 일: Dockerfile로 이미지를 빌드하고, deploy/compose.prod.yaml을 "가짜 값 + 이 실행 전용 임시 볼륨"으로 띄운 뒤
#   MySQL 파일 시크릿 초기화(소유자·모드 포함), Redis 인증, Flyway 적용, actuator 헬스를 확인하고 이 compose 프로젝트만 정리한다.
# 하지 않는 일: 실제 자격 증명·OAuth·KAMIS·외부 DB 사용, 러너 밖 서비스 접속(이미지·Maven 의존성 내려받기 제외), 비밀 값 출력.
#
# 비밀 취급: 모든 값은 이 스크립트가 즉석에서 만든 가짜 값이다. 생성 즉시 ::add-mask::로 로그에서 가리고, 파일(권한 700/600)로만 두며
# 값·환경 변수·`docker compose config` 결과를 출력하지 않는다(config는 jq로 걸러 불리언만 쓴다).
set -Eeuo pipefail
umask 077

PROJECT="agrihungry-ci-${GITHUB_RUN_ID:?GITHUB_RUN_ID 없음(Actions 전용)}-${GITHUB_RUN_ATTEMPT:-1}"
STACK_DIR="${RUNNER_TEMP:?RUNNER_TEMP 없음(Actions 전용)}/${PROJECT}"
IMAGE="agrihungry-be:ci-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT:-1}"
MIGRATION_DIR="src/main/resources/db/migration"

# 정리 범위를 이 이름으로만 좁힌다. 형식이 틀리면(빈 값 포함) 아무것도 지우지 않고 중단한다.
[[ $PROJECT =~ ^agrihungry-ci-[0-9]+-[0-9]+$ ]] || { echo "::error::프로젝트 이름 형식 오류"; exit 2; }

log() { printf '%s\n' "$*"; }
die() { printf '::error::%s\n' "$*"; exit 1; }
mask() { printf '::add-mask::%s\n' "$1"; }
dc() { docker compose -p "$PROJECT" --env-file "$STACK_DIR/prod.env" -f "$STACK_DIR/compose.prod.yaml" "$@"; }

require_tools() {
  local t
  for t in docker jq openssl curl sudo; do
    command -v "$t" >/dev/null || die "필요한 도구 없음: $t"
  done
  docker compose version >/dev/null || die "docker compose 플러그인 없음"
}

# ---------------------------------------------------------------- build
build_image() {
  log "== 이미지 빌드: Dockerfile (태그 $IMAGE)"
  docker build --pull --tag "$IMAGE" .
}

# ---------------------------------------------------------------- prepare
gen_hex() { openssl rand -hex 24; }

# deploy/prod.env.example을 바탕으로 가짜 값을 채운 prod.env를 만든다.
# 예시 파일에 없는 키를 덮어쓰려 하거나, 채우지 않은 빈 필수 값이 남으면 실패한다(예시와 점검의 어긋남을 드러낸다).
write_env() {
  local example=deploy/prod.env.example out="$STACK_DIR/prod.env"
  local allowed_blank=" AUTH_TRUSTED_PROXIES KAMIS_API_KEY "   # 의도적으로 비어 있는 값(예시 파일 주석 참고)
  local -A ovr=() seen=()
  local db_password redis_password jwt_secret line key k
  local -a unhandled=()

  db_password=$(gen_hex); redis_password=$(gen_hex); jwt_secret=$(openssl rand -base64 32)
  mask "$db_password"; mask "$redis_password"; mask "$jwt_secret"

  ovr[APP_IMAGE]=$IMAGE
  # 점검용 임시 한도. 운영 사양 근거가 아니다(러너 메모리에 맞춘 값일 뿐).
  ovr[APP_MEM_LIMIT]=768m
  ovr[MYSQL_MEM_LIMIT]=1g
  ovr[REDIS_MEM_LIMIT]=256m
  ovr[MYSQL_INNODB_BUFFER_POOL_SIZE]=256M
  ovr[REDIS_MAXMEMORY]=128mb
  ovr[DB_PASSWORD]=$db_password
  ovr[REDIS_PASSWORD]=$redis_password
  ovr[JWT_SECRET]=$jwt_secret

  grep -Eq '^(MYSQL_ROOT|MYSQL_BACKUP)' "$example" && die "$example에 MySQL root·백업 비밀 키가 있다(앱 컨테이너로 들어간다)"

  : > "$out"
  while IFS= read -r line || [[ -n $line ]]; do
    line=${line%$'\r'}
    if [[ $line =~ ^([A-Za-z_][A-Za-z0-9_]*)= ]]; then
      key=${BASH_REMATCH[1]}
      if [[ -v ovr[$key] ]]; then
        printf '%s=%s\n' "$key" "${ovr[$key]}" >> "$out"
        seen[$key]=1
        continue
      fi
      if [[ -z ${line#*=} && $allowed_blank != *" $key "* ]]; then
        unhandled+=("$key")
      fi
    fi
    printf '%s\n' "$line" >> "$out"
  done < "$example"

  for k in "${!ovr[@]}"; do
    [[ -v seen[$k] ]] || die "예시 파일에 키가 없다: $k"
  done
  if ((${#unhandled[@]} > 0)); then
    die "점검이 채우지 않은 빈 값이 예시에 있다(점검 스크립트에 가짜 값을 추가): ${unhandled[*]}"
  fi
  chmod 600 "$out"
}

# MySQL root 비밀번호 파일: 컨테이너의 mysql 사용자(uid:gid)가 소유하는 0400.
# 근거(정적): 공식 mysql 이미지 엔트리포인트는 root로 *_FILE을 읽은 뒤 mysql 사용자로 전환해 같은 스크립트를 다시 실행하므로 그 사용자가 읽을 수 있어야 한다.
# 백업 비밀번호 파일은 어떤 초기화 경로에서도 읽히지 않으므로 러너 사용자 소유 0600을 유지한다(compose 파일 주석·가이드 5절과 같은 구성).
prepare_secret_ownership() {
  local image uid gid f="$STACK_DIR/secrets/mysql_root_password"
  dc pull --quiet mysql redis
  image=$(dc config --format json | jq -r '.services.mysql.image')
  [[ -n $image && $image != null ]] || die "mysql 이미지 참조를 얻지 못했다"
  uid=$(docker run --rm --pull never --network none --entrypoint id "$image" -u mysql)
  gid=$(docker run --rm --pull never --network none --entrypoint id "$image" -g mysql)
  [[ $uid =~ ^[0-9]+$ && $gid =~ ^[0-9]+$ ]] || die "mysql 사용자 uid/gid를 확인하지 못했다"
  # 순서 중요: 모드는 아직 러너 사용자가 소유일 때 먼저 바꾼다. chown 뒤에는 러너가 소유자가 아니라서 chmod가 "Operation not permitted"로 실패한다
  # (PR #28 CI 실패 원인). 이 파일은 chown 이후 러너가 더 읽지 않는다(내용은 위에서 마스킹 완료, 이후엔 stat·컨테이너 쪽 읽기만 한다).
  chmod 0400 "$f"
  sudo chown "$uid:$gid" "$f"
  printf '%s:%s\n' "$uid" "$gid" > "$STACK_DIR/mysql-ids"
  log "mysql 사용자 uid:gid = $uid:$gid, root 비밀 파일 = 0400 해당 소유"
}

prepare_stack() {
  require_tools
  [[ -f deploy/compose.prod.yaml && -f deploy/prod.env.example ]] || die "저장소 루트에서 실행해야 한다"
  rm -rf "$STACK_DIR"
  install -d -m 700 "$STACK_DIR" "$STACK_DIR/secrets"
  # 워크스페이스가 아니라 러너 임시 디렉터리에서 실행한다: compose의 ./prod.env, ./secrets가 모두 이 디렉터리를 가리킨다.
  cp deploy/compose.prod.yaml "$STACK_DIR/compose.prod.yaml"
  write_env
  local f
  for f in mysql_root_password mysql_backup_password; do
    gen_hex > "$STACK_DIR/secrets/$f"
    mask "$(<"$STACK_DIR/secrets/$f")"
    chmod 600 "$STACK_DIR/secrets/$f"
  done
  prepare_secret_ownership
  dc config --quiet
  log "가짜 값 스택 준비 완료(프로젝트 $PROJECT)"
}

# ---------------------------------------------------------------- up
start_stack() {
  # app 이미지는 로컬 빌드 태그이므로 pull하지 않는다(--pull never). mysql·redis는 위에서 미리 받았다.
  dc up --detach --wait --wait-timeout 420 --pull never
}

# ---------------------------------------------------------------- verify
FAILED=0
pass() { log "PASS  $1"; }
fail() { log "FAIL  $1"; FAILED=1; }
run_check() { # run_check "설명" 함수 [인자...]
  local name=$1; shift
  if "$@"; then pass "$name"; else fail "$name"; fi
}

check_ports_loopback_only() {
  # 게시 포트는 app의 127.0.0.1:8080 하나뿐이어야 한다. config 결과는 출력하지 않고 jq 판정만 쓴다.
  dc config --format json | jq -e '
    ([.services | to_entries[] | select((.value.ports // []) | length > 0) | .key] == ["app"])
    and ((.services.app.ports | length) == 1)
    and (.services.app.ports[0].host_ip == "127.0.0.1")
    and ((.services.app.ports[0].target | tonumber) == 8080)' >/dev/null
}
check_runtime_binding() { [[ $(dc port app 8080) == "127.0.0.1:8080" ]]; }

check_root_secret_perms() {
  local ids; ids=$(<"$STACK_DIR/mysql-ids")
  [[ $(stat -c '%a %u:%g' "$STACK_DIR/secrets/mysql_root_password") == "400 $ids" ]]
}
check_mysql_user_reads_root_secret() { dc exec -T --user mysql mysql test -r /run/secrets/mysql_root_password; }
check_root_login_with_secret() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -h127.0.0.1 -uroot -N -B -e "SELECT 1"' >/dev/null
}
check_root_login_wrong_password_rejected() {
  ! dc exec -T mysql sh -c 'MYSQL_PWD="not-the-root-password" exec mysql -h127.0.0.1 -uroot -N -B -e "SELECT 1"' >/dev/null 2>&1
}
check_backup_secret_root_only() {
  dc exec -T mysql test -s /run/secrets/mysql_backup_password \
    && ! dc exec -T --user mysql mysql test -r /run/secrets/mysql_backup_password
}

mysql_app_query() { # 앱 계정으로 조회(비밀번호는 컨테이너 환경에서만 읽는다)
  dc exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -h127.0.0.1 -u"$MYSQL_USER" -N -B "$MYSQL_DATABASE" -e "$1"' sh "$1"
}
check_flyway_applied() {
  local expected applied failed
  expected=$(find "$MIGRATION_DIR" -maxdepth 1 -name 'V*.sql' | wc -l | tr -d ' ')
  applied=$(mysql_app_query "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1")
  failed=$(mysql_app_query "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0")
  log "      flyway: 파일 $expected개, 적용 성공 $applied개, 실패 $failed개"
  [[ $expected -gt 0 && $applied == "$expected" && $failed == 0 ]]
}

check_redis_unauth_rejected() {
  local out; out=$(dc exec -T redis sh -c 'unset REDISCLI_AUTH; redis-cli ping' 2>&1 || true)
  [[ $out == *NOAUTH* ]]
}
check_redis_wrong_password_rejected() {
  local out; out=$(dc exec -T redis sh -c 'unset REDISCLI_AUTH; redis-cli --no-auth-warning -a not-the-redis-password ping' 2>&1 || true)
  [[ $out == *WRONGPASS* ]]
}
check_redis_auth_ping() { [[ $(dc exec -T redis redis-cli ping 2>&1 || true) == PONG ]]; }
check_redis_config() {
  [[ $(dc exec -T redis redis-cli config get maxmemory-policy | tail -n1) == noeviction ]] \
    && [[ $(dc exec -T redis redis-cli config get appendonly | tail -n1) == yes ]] \
    && [[ $(dc exec -T redis redis-cli config get maxmemory | tail -n1) == 134217728 ]]
}

wait_actuator_up() {
  local i body
  for i in $(seq 1 90); do
    [[ $(dc ps --format '{{.State}}' app) == running ]] || return 1
    if body=$(curl -fsS --max-time 5 http://127.0.0.1:8080/actuator/health 2>/dev/null) \
      && [[ $(jq -r '.status' <<<"$body") == UP ]]; then
      return 0
    fi
    sleep 2
  done
  return 1
}
component_health() { # db·redis 구성요소. 경로가 없으면(404) 경고만 하고 넘어간다(이름 가정 때문에 점검이 막히지 않게).
  local code
  code=$(curl -sS -o "$STACK_DIR/.health.json" -w '%{http_code}' --max-time 5 "http://127.0.0.1:8080/actuator/health/$1" || true)
  case $code in
    200) [[ $(jq -r '.status' "$STACK_DIR/.health.json") == UP ]] ;;
    404) printf '::warning::/actuator/health/%s 경로가 없다(404). 이 구성요소의 개별 상태는 확인하지 못했다.\n' "$1"; return 0 ;;
    *) return 1 ;;
  esac
}

check_app_nonroot() { [[ $(dc exec -T app id -u) == 10001 ]]; }
check_app_pid1_java() {
  dc exec -T app sh -c 'case "$(tr "\0" "\n" </proc/1/cmdline | head -n1)" in java|*/java) exit 0 ;; *) exit 1 ;; esac'
}
check_app_prod_profile() { dc logs --no-color --no-log-prefix app 2>&1 | grep -F 'profile is active: "prod"' >/dev/null; }
check_app_without_root_secret() {
  local names
  names=$(dc exec -T app sh -c 'env | cut -d= -f1')   # 변수 이름만 가져온다(값은 가져오지 않는다)
  ! grep -Eq '^MYSQL_(ROOT|BACKUP)' <<<"$names" \
    && dc exec -T app sh -c 'test ! -e /run/secrets/mysql_root_password && test ! -e /run/secrets/mysql_backup_password'
}

verify_stack() {
  run_check "게시 포트가 app의 127.0.0.1:8080 하나뿐(compose 해석)" check_ports_loopback_only
  run_check "app 실제 바인딩이 127.0.0.1:8080" check_runtime_binding
  run_check "root 비밀 파일이 mysql uid:gid 소유 0400" check_root_secret_perms
  run_check "컨테이너의 mysql 사용자가 root 비밀 파일을 읽을 수 있음" check_mysql_user_reads_root_secret
  run_check "파일 시크릿으로 초기화된 root 비밀번호로 로그인" check_root_login_with_secret
  run_check "틀린 root 비밀번호는 거부" check_root_login_wrong_password_rejected
  run_check "백업 비밀 파일은 root만 읽음(mysql 사용자는 못 읽음)" check_backup_secret_root_only
  run_check "Flyway 마이그레이션 전부 성공 적용" check_flyway_applied
  run_check "Redis: 인증 없는 요청은 NOAUTH로 거부" check_redis_unauth_rejected
  run_check "Redis: 틀린 비밀번호는 WRONGPASS로 거부" check_redis_wrong_password_rejected
  run_check "Redis: 올바른 비밀번호로 PING=PONG" check_redis_auth_ping
  run_check "Redis: noeviction·AOF·maxmemory 설정 반영" check_redis_config
  run_check "actuator /health = UP (앱이 prod 프로필로 MySQL·Redis에 접속)" wait_actuator_up
  run_check "actuator /health/db 가 UP(또는 경로 없음 경고)" component_health db
  run_check "actuator /health/redis 가 UP(또는 경로 없음 경고)" component_health redis
  run_check "app 컨테이너가 비루트(uid 10001)" check_app_nonroot
  run_check "app의 PID 1이 java" check_app_pid1_java
  run_check "app 로그에 prod 프로필 활성화" check_app_prod_profile
  run_check "app 컨테이너에 MySQL root·백업 비밀이 없음(환경 변수 이름·마운트)" check_app_without_root_secret
  ((FAILED == 0)) || die "스택 점검 실패 항목이 있다(위 FAIL 줄)"
  log "모든 점검 통과"
}

# ---------------------------------------------------------------- diagnose / cleanup
diagnose() {
  [[ -f $STACK_DIR/prod.env ]] || { log "스택이 준비되지 않아 진단할 것이 없다"; return 0; }
  dc ps --all --format 'table {{.Service}}\t{{.State}}\t{{.Health}}\t{{.ExitCode}}' || true
  local s
  for s in mysql redis app; do
    printf -- '--- %s (마지막 60줄; 생성한 가짜 값은 ::add-mask::로 가려진다)\n' "$s"
    dc logs --no-color --tail 60 "$s" 2>&1 || true
  done
}

cleanup() {
  set +e
  # 1) compose가 아는 범위: 이 프로젝트의 컨테이너·네트워크·익명/명명 볼륨(-v)
  if [[ -f $STACK_DIR/compose.prod.yaml && -f $STACK_DIR/prod.env ]]; then
    dc down --volumes --remove-orphans --timeout 30
  fi
  # 2) 준비 단계 도중 실패해 위가 건너뛰어졌을 때를 위한, 이 프로젝트 라벨로만 좁힌 정리
  local lbl="label=com.docker.compose.project=$PROJECT"
  docker ps -aq --filter "$lbl" | xargs -r docker rm -f -v
  docker volume ls -q --filter "$lbl" | xargs -r docker volume rm -f
  docker network ls -q --filter "$lbl" | xargs -r docker network rm
  docker image rm "$IMAGE" >/dev/null 2>&1
  sudo rm -rf "$STACK_DIR"
  local left
  left=$(( $(docker ps -aq --filter "$lbl" | wc -l) + $(docker volume ls -q --filter "$lbl" | wc -l) + $(docker network ls -q --filter "$lbl" | wc -l) ))
  if ((left == 0)); then log "정리 완료: 프로젝트 $PROJECT 의 컨테이너·볼륨·네트워크 0개"
  else printf '::warning::정리 후에도 프로젝트 %s 자원 %d개가 남았다\n' "$PROJECT" "$left"; fi
  return 0
}

usage() { log "사용법: $0 {build|prepare|start|verify|diagnose|cleanup}"; }

main() {
  case "${1:-}" in
    build) require_tools; build_image ;;
    prepare) prepare_stack ;;
    start) start_stack ;;
    verify) verify_stack ;;
    diagnose) diagnose ;;
    cleanup) cleanup ;;
    *) usage; exit 2 ;;
  esac
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then main "$@"; fi
