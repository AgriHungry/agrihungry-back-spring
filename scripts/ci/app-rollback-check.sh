#!/usr/bin/env bash
# SCRUM-79: GitHub-hosted runner의 pull_request 전용 "이전 앱 버전 격리 재배포" 점검. 로컬·운영 호스트에서 실행하지 않는다.
# (.github/workflows/app-rollback-check.yml이 단계별로 호출한다.)
#
# 하는 일: 현재 소스와 이전 커밋(PR head와 PR base의 유일한 공통 조상, rollback-source-check.sh)의 이미지를 각각 빌드하고, 일회용 compose 스택에 현재 앱을 띄워 합성 계정의 가입·로그인·
#   M-5 비밀번호 변경·세션 전환을 확인한 뒤, 같은 MySQL·Redis를 둔 채 app 서비스만 이전 이미지로 다시 만들어 헬스, DB·Redis 동일성,
#   Flyway 이력 불변, 새·옛 비밀번호 로그인, 현재 버전이 남긴 세션의 재발급을 확인한다. 하나라도 FAIL·UNKNOWN이면 실패로 끝난다.
# 격리: app·MySQL·Redis는 이 실행의 Docker internal 네트워크 하나에만 붙고 호스트 포트를 게시하지 않는다.
#   러너는 그 브리지의 app 컨테이너 내부 주소로 직접 접속한다. 격리는 실제 구성과 컨테이너의 경로표로 확인하며 외부 주소에 접속해 보지 않는다.
# 하지 않는 일: 실제 자격 증명·실데이터·운영 서버·R2·OAuth·KAMIS 사용, 레지스트리 게시·배포, 비밀번호·토큰·쿠키·응답 본문 출력이나 업로드.
# 보여 주지 않는 것: 운영 롤백 절차·중단 시간·이미지 보관, 스키마가 다른 버전 사이의 롤백.
#   앱 이미지 전달(SCRUM-32)·재설정 메일(SCRUM-26)은 꺼진 상태(IMAGE_DELIVERY_BASE_URL 빈 값, 저장소 none,
#   PASSWORD_RESET_MAIL_ENABLED=false)만 다룬다. 켠 상태에서의 롤백은 확인하지 않는다.
#   이전·현재의 src/main·pom.xml이 같으면 서로 다른 앱 코드 사이의 호환성은 보여 주지 않는다(build 단계가 차이 파일 수를 남긴다).
#
# deploy-stack-check.sh를 source해 스택 준비·준비 대기·정리 함수를 그대로 쓴다. 앱에 닿는 경로만 dc()·fetch_health()를 대신해 바꾼다.
# SC2016: 작은따옴표 안의 $·백틱은 컨테이너 셸에서 확장하거나 SQL·Lua 문자 그대로 넘기려는 것이다.
# shellcheck disable=SC2016

[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${GITHUB_EVENT_NAME:-} == pull_request ]] \
  || { echo "::error::GitHub-hosted runner의 pull_request 전용이다. 다른 환경에서는 실행하지 않는다." >&2; exit 2; }

# shellcheck source=scripts/ci/deploy-stack-check.sh
source "$(dirname "${BASH_SOURCE[0]}")/deploy-stack-check.sh"   # set -Eeuo pipefail, umask 077 포함
# shellcheck source=scripts/ci/rollback-source-check.sh
source "$(dirname "${BASH_SOURCE[0]}")/rollback-source-check.sh"   # resolve_previous_sha(읽기 전용 git)

RUN_KEY="${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT:-1}"
PROJECT="agrihungry-rollback-$RUN_KEY"
[[ $PROJECT =~ ^agrihungry-rollback-[0-9]+-[0-9]+$ ]] || die "프로젝트 이름 형식 오류"
STACK_DIR="$RUNNER_TEMP/$PROJECT"
WORK_DIR="$RUNNER_TEMP/$PROJECT-work"   # 합성 자격 증명·응답·스냅숏. 700, 업로드하지 않고 cleanup에서 지운다.

# 이전 버전: 고정값이 아니다. build·rollback·verify 단계마다 resolve_previous가 PR head(CURRENT_SHA)와
# PR base(PR_BASE_SHA, pull_request 이벤트의 base.sha)의 유일한 공통 조상으로 정한다. 입력이 같으므로 단계마다 같은 커밋이다.
# 마이그레이션 tree가 다르면 build 단계에서 실패한다. 근거: docs/verification/SCRUM-79-isolated-app-rollback.md §12
PREVIOUS_SHA=""
CURRENT_IMAGE="agrihungry-be:rollback-$RUN_KEY-current"
PREVIOUS_IMAGE="agrihungry-be:rollback-$RUN_KEY-previous"
# shellcheck disable=SC2034  # source한 스크립트의 write_env·cleanup이 쓴다.
IMAGE=$CURRENT_IMAGE
PREVIOUS_SRC="$WORK_DIR/previous-src"
# 양쪽 소스·이미지에 있어야 하는 클래스: 인증·M-5·앱 이미지 전달 컨트롤러, SMTP 재설정 메일 어댑터.
# 두 이미지는 클래스 유무가 아니라 revision 라벨과 이미지 ID로 구분한다(앱 소스가 같은 두 커밋일 수 있다).
AUTH_CLASS=com/agrihungry/auth/controller/AuthController
PASSWORD_CLASS=com/agrihungry/auth/controller/PasswordController
DELIVERY_CLASS=com/agrihungry/member/controller/ProfileImageDeliveryController
MAILER_CLASS=com/agrihungry/auth/mail/SmtpPasswordResetMailer
# 앱 이미지 전달 프로필 경로의 형식에 맞는, 존재하지 않는 파일 이름
PROBE_FILE=00000000-0000-0000-0000-000000000000.png
ORIGIN=https://rollback-check.example.invalid
NETWORK="${PROJECT}_backend"   # 이 실행의 internal 네트워크. app·mysql·redis가 붙는 유일한 네트워크다.
SERVICES=(app mysql redis)
EMAIL="rollback-$RUN_KEY@example.invalid"
HTTP_STATUS=000

# deploy-stack-check.sh의 dc()를 대신한다: 격리 네트워크 덮어쓰기 파일이 있으면 함께 읽는다.
dc() {
  local -a files=(-f "$STACK_DIR/compose.prod.yaml")
  [[ ! -f $STACK_DIR/compose.isolation.yaml ]] || files+=(-f "$STACK_DIR/compose.isolation.yaml")
  docker compose -p "$PROJECT" --env-file "$STACK_DIR/prod.env" "${files[@]}" "$@"
}

finish_checks() {
  ((FAILED == 0)) || die "$1 단계에 실패 항목이 있다(위 FAIL 줄)"
  ((UNKNOWNS == 0)) || die "$1 단계에 확인하지 못한 항목이 있다(위 UNKNOWN 줄). 성공으로 처리하지 않는다."
  log "$1 단계: 실패·미확인 항목 없음"
}

# ---------------------------------------------------------------- build
# PR head·base로 이전 커밋을 정한다. HEAD = CURRENT_SHA, 공통 조상 하나, 이전 ≠ 현재, 조상 관계, 마이그레이션 tree 동일은
# resolve_previous_sha가 확인하고, 어긋나면 SHA 없이 실패한다(고정 SHA·HEAD로 대신하지 않는다).
resolve_previous() {
  PREVIOUS_SHA=$(resolve_previous_sha "${CURRENT_SHA:-}" "${PR_BASE_SHA:-}" "$MIGRATION_DIR") \
    || die "이전 버전 소스를 정하지 못했다(위 ::error:: 줄). 다른 커밋으로 대신하지 않는다."
  [[ $PREVIOUS_SHA =~ ^[0-9a-f]{40}$ && $PREVIOUS_SHA != "$CURRENT_SHA" ]] || die "이전 버전 SHA가 올바르지 않다"
}

check_sources() {
  local current_tree path
  [[ $(git rev-parse HEAD) == "$CURRENT_SHA" ]] || die "체크아웃한 커밋이 PR head와 다르다"
  current_tree=$(git rev-parse "HEAD:$MIGRATION_DIR")
  [[ $(git rev-parse "$PREVIOUS_SHA:$MIGRATION_DIR") == "$current_tree" ]] \
    || die "Flyway 마이그레이션이 두 버전에서 다르다. 앱만 되돌리는 이 점검의 범위가 아니다."
  [[ -z $(git status --porcelain -- "$MIGRATION_DIR" src pom.xml Dockerfile deploy) ]] || die "작업 트리가 커밋과 다르다"
  log "Flyway 마이그레이션 동일: $MIGRATION_DIR tree $current_tree"
  [[ -z ${GITHUB_STEP_SUMMARY:-} ]] \
    || printf -- '- 이전 소스: PR base `%s`와 PR head `%s`의 merge-base `%s`, 마이그레이션 tree `%s`\n' \
      "$PR_BASE_SHA" "$CURRENT_SHA" "$PREVIOUS_SHA" "$current_tree" >> "$GITHUB_STEP_SUMMARY"
  for path in src/main/resources pom.xml Dockerfile deploy src/main/java; do
    if [[ $(git rev-parse "$PREVIOUS_SHA:$path") == $(git rev-parse "HEAD:$path") ]]; then
      log "  $path: 동일"
    else
      log "  $path: 다름"
    fi
  done
  local class
  for class in "$AUTH_CLASS" "$PASSWORD_CLASS" "$DELIVERY_CLASS" "$MAILER_CLASS"; do
    git cat-file -e "HEAD:src/main/java/$class.java" || die "현재 소스에 필수 클래스가 없다: ${class##*/}"
    git cat-file -e "$PREVIOUS_SHA:src/main/java/$class.java" || die "이전 소스에 필수 클래스가 없다: ${class##*/}"
  done
  report_app_diff
}

# 이전↔현재의 앱 소스(src/main·pom.xml) 차이 파일 수를 로그와 job summary에 남긴다. 0이어도 실패가 아니다.
report_app_diff() {
  local changed count message
  changed=$(git diff --name-only --no-renames "$PREVIOUS_SHA" HEAD -- src/main pom.xml) || die "앱 소스 차이를 계산하지 못했다"
  count=$(sed '/^$/d' <<<"$changed" | wc -l)
  count=$((count))
  if ((count == 0)); then
    message="이전↔현재 src/main·pom.xml 차이: 없음(파일 0개). 앱 소스 동일: 이번 실행은 재배포 절차와 상태 보존만 확인한다."
  else
    message="이전↔현재 src/main·pom.xml 차이: 있음(파일 ${count}개)"
  fi
  log "$message"
  [[ -z ${GITHUB_STEP_SUMMARY:-} ]] || printf -- '- %s\n' "$message" >> "$GITHUB_STEP_SUMMARY"
}

image_has_class() { # 이미지, 클래스 경로
  docker run --rm --pull never --network none --entrypoint test "$1" -f "/app/BOOT-INF/classes/$2.class"
}

check_image_revision() { # current|previous, 이미지, 기대 SHA
  local got
  got=$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$2") \
    || die "$1 이미지의 revision 라벨을 읽지 못했다"
  [[ $got == "$3" ]] || die "$1 이미지의 revision 라벨이 기대 SHA와 다르다: 기대=$3 실제=${got:-없음}"
}

build_both() {
  require_tools
  install -d -m 700 "$WORK_DIR"
  check_sources
  log "== 이미지 빌드: 현재 $CURRENT_SHA"
  docker build --pull --label "org.opencontainers.image.revision=$CURRENT_SHA" --tag "$CURRENT_IMAGE" .
  log "== 이미지 빌드: 이전 $PREVIOUS_SHA (git archive로 꺼낸 추적 파일만, 같은 베이스 이미지)"
  rm -rf "$PREVIOUS_SRC"
  install -d -m 755 "$PREVIOUS_SRC"
  # 체크아웃한 현재 소스와 같은 파일 모드로 풀어 두 빌드의 조건을 맞춘다.
  git archive --format=tar "$PREVIOUS_SHA" | (umask 022 && tar -x -C "$PREVIOUS_SRC")
  docker build --label "org.opencontainers.image.revision=$PREVIOUS_SHA" --tag "$PREVIOUS_IMAGE" "$PREVIOUS_SRC"

  docker image inspect -f '{{.Id}}' "$CURRENT_IMAGE" > "$WORK_DIR/current.image-id"
  docker image inspect -f '{{.Id}}' "$PREVIOUS_IMAGE" > "$WORK_DIR/previous.image-id"
  [[ $(<"$WORK_DIR/current.image-id") != "$(<"$WORK_DIR/previous.image-id")" ]] || die "두 이미지 ID가 같다"
  check_image_revision current "$CURRENT_IMAGE" "$CURRENT_SHA"
  check_image_revision previous "$PREVIOUS_IMAGE" "$PREVIOUS_SHA"
  local class image_ref
  for image_ref in "$CURRENT_IMAGE" "$PREVIOUS_IMAGE"; do
    for class in "$AUTH_CLASS" "$PASSWORD_CLASS" "$DELIVERY_CLASS" "$MAILER_CLASS"; do
      image_has_class "$image_ref" "$class" || die "이미지에 필수 클래스가 없다: $image_ref ${class##*/}"
    done
  done

  local row
  for row in "current $CURRENT_SHA $CURRENT_IMAGE" "previous $PREVIOUS_SHA $PREVIOUS_IMAGE"; do
    local side sha image
    read -r side sha image <<<"$row"
    log "$side: source=$sha image=$image id=$(<"$WORK_DIR/$side.image-id")"
    [[ -z ${GITHUB_STEP_SUMMARY:-} ]] \
      || printf -- '- %s: source `%s`, image `%s`, id `%s`\n' "$side" "$sha" "$image" "$(<"$WORK_DIR/$side.image-id")" >> "$GITHUB_STEP_SUMMARY"
  done
}

# ---------------------------------------------------------------- isolation
# 세 서비스를 internal 네트워크 하나에만 붙이고 app의 호스트 포트 게시를 없앤다(!reset: compose 파일 병합에서 목록을 비운다).
write_isolation() {
  cat > "$STACK_DIR/compose.isolation.yaml" <<'YAML'
services:
  app:
    ports: !reset []
    networks: [backend]
  mysql:
    networks: [backend]
  redis:
    networks: [backend]
networks:
  backend:
    driver: bridge
    internal: true
    enable_ipv6: false
YAML
  [[ $(grep -c '^CORS_ALLOWED_ORIGINS=' "$STACK_DIR/prod.env") == 1 ]] || die "prod.env의 CORS_ALLOWED_ORIGINS 줄이 하나가 아니다"
  sed -i "s|^CORS_ALLOWED_ORIGINS=.*|CORS_ALLOWED_ORIGINS=$ORIGIN|" "$STACK_DIR/prod.env"
  dc config --quiet
}

# 컨테이너를 띄우기 전의 관문. config 결과에는 비밀이 있으므로 출력하지 않고 jq 판정만 쓴다.
compose_isolated() { # 표준 입력: docker compose config --format json
  jq -e --arg net "$NETWORK" '
    ((.services | keys) == ["app", "mysql", "redis"])
    and all(.services[];
      (((.ports // []) | length) == 0)
      and (has("network_mode") | not)
      and (((.networks // {}) | keys) == ["backend"]))
    and (.networks.backend.name == $net)
    and (.networks.backend.internal == true)
    and ((.networks.backend.external // false) == false)' >/dev/null
}
check_compose_isolation() { dc config --format json | compose_isolated; }

# internal 네트워크 컨테이너의 DNS 질의가 외부 이름 서버로 전달되던 결함(CVE-2024-29018)이 고쳐진 엔진인지. 26 이상만 받는다.
check_engine_version() {
  local version
  version=$(docker version --format '{{.Server.Version}}') || return 2
  log "      Docker Engine $version"
  [[ $version =~ ^([0-9]+)\. ]] || return 2
  ((10#${BASH_REMATCH[1]} >= 26))
}

service_id() { # 서비스. 컨테이너가 정확히 하나일 때 전체 ID
  local cid
  cid=$(dc ps --all -q "$1") || return 1
  [[ -n $cid && $cid != *$'\n'* ]] || return 1
  docker inspect -f '{{.Id}}' "$cid"
}
service_networks() {
  local cid
  cid=$(service_id "$1") || return 1
  docker inspect -f '{{range $name, $net := .NetworkSettings.Networks}}{{println $name}}{{end}}' "$cid" \
    | sed '/^$/d' | LC_ALL=C sort | paste -sd' ' -
}
check_network_layout() {
  local svc cid expected="" members
  [[ $(docker network ls --filter "label=com.docker.compose.project=$PROJECT" --format '{{.Name}}') == "$NETWORK" ]] \
    || { log "      이 프로젝트의 네트워크가 $NETWORK 하나가 아니다"; return 1; }
  [[ $(docker network inspect -f '{{.Driver}} {{.Internal}} {{.EnableIPv6}} {{index .Labels "com.docker.compose.project"}}' "$NETWORK") == "bridge true false $PROJECT" ]] \
    || { log "      네트워크 속성(bridge, internal, IPv6 끔, 이 프로젝트 라벨)이 다르다"; return 1; }
  for svc in "${SERVICES[@]}"; do
    [[ $(service_networks "$svc") == "$NETWORK" ]] || { log "      $svc 가 $NETWORK 외의 네트워크 구성이다"; return 1; }
    cid=$(service_id "$svc") || return 1
    expected+="$cid"$'\n'
  done
  members=$(docker network inspect -f '{{range $id, $c := .Containers}}{{println $id}}{{end}}' "$NETWORK") || return 1
  [[ $(sed '/^$/d' <<<"$members" | LC_ALL=C sort) == "$(sed '/^$/d' <<<"$expected" | LC_ALL=C sort)" ]] \
    || { log "      $NETWORK 에 붙은 컨테이너가 app·mysql·redis 셋과 다르다"; return 1; }
}

ports_unpublished() { # 표준 입력: {"bindings": HostConfig.PortBindings, "ports": NetworkSettings.Ports, "all": PublishAllPorts}
  jq -e '
    (((.bindings // {}) | length) == 0)
    and (([(.ports // {})[] | (. // [])[]] | length) == 0)
    and (.all == false)' >/dev/null
}
check_no_published_ports() {
  local svc cid state
  for svc in "${SERVICES[@]}"; do
    cid=$(service_id "$svc") || return 1
    state=$(docker inspect -f '{"bindings":{{json .HostConfig.PortBindings}},"ports":{{json .NetworkSettings.Ports}},"all":{{json .HostConfig.PublishAllPorts}}}' "$cid") || return 1
    ports_unpublished <<<"$state" || { log "      $svc 에 호스트 포트 게시가 있다"; return 1; }
  done
}

# 표준 입력: 컨테이너의 /proc/net/route(IPv4). 0=직결 경로만 있음, 1=기본 경로나 게이트웨이를 거치는 경로가 있음, 2=판정할 수 없음
only_direct_routes() {
  local iface dest gateway mask rest rows=0
  read -r iface rest || return 2
  [[ $iface == Iface ]] || return 2
  while read -r _ dest gateway _ _ _ _ mask _; do   # 열: Iface Destination Gateway Flags RefCnt Use Metric Mask ...
    [[ $dest =~ ^[0-9A-F]{8}$ && $gateway =~ ^[0-9A-F]{8}$ && $mask =~ ^[0-9A-F]{8}$ ]] || return 2
    [[ $gateway == 00000000 && $mask != 00000000 ]] || return 1
    rows=$((rows + 1))
  done
  ((rows > 0)) || return 2
}
check_no_default_route() {
  local svc routes rc
  for svc in "${SERVICES[@]}"; do
    routes=$(dc exec -T "$svc" cat /proc/net/route </dev/null) || { log "      $svc 의 경로표를 읽지 못했다"; return 2; }
    rc=0
    only_direct_routes <<<"$routes" || rc=$?
    ((rc == 0)) || { log "      $svc 의 경로표: 직결 경로만 있다고 확인되지 않는다"; return "$rc"; }
  done
}

tcp_from() { # 서비스, 호스트, 포트
  dc exec -T "$1" timeout 5 bash -c 'exec 3<>"/dev/tcp/$0/$1"' "$2" "$3" </dev/null >/dev/null 2>&1
}
check_internal_tcp() { tcp_from app mysql 3306 && tcp_from app redis 6379; }

# ---------------------------------------------------------------- local path (runner -> app)
private_ipv4() { # RFC 1918 주소만
  local a b c d n
  [[ $1 =~ ^([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})\.([0-9]{1,3})$ ]] || return 1
  a=${BASH_REMATCH[1]} b=${BASH_REMATCH[2]} c=${BASH_REMATCH[3]} d=${BASH_REMATCH[4]}
  for n in "$a" "$b" "$c" "$d"; do ((10#$n <= 255)) || return 1; done
  ((10#$a == 10 || (10#$a == 172 && 10#$b >= 16 && 10#$b <= 31) || (10#$a == 192 && 10#$b == 168)))
}
# app을 다시 만들면 주소가 바뀔 수 있으므로 요청할 때마다 읽는다.
app_address() {
  local cid address
  cid=$(service_id app) || return 1
  address=$(docker inspect -f "{{with index .NetworkSettings.Networks \"$NETWORK\"}}{{.IPAddress}}{{end}}" "$cid") || return 1
  private_ipv4 "$address" || return 1
  printf '%s' "$address"
}
app_url() { # 경로
  local address
  address=$(app_address) || return 1
  printf 'http://%s:8080%s' "$address" "$1"
}
# deploy-stack-check.sh의 fetch_health()를 대신한다: wait_app_ready가 app의 내부 주소를 쓴다.
fetch_health() {
  local url
  url=$(app_url /actuator/health) || return 1
  curl -fsS --noproxy '*' --max-time 5 "$url" 2>/dev/null
}
direct_route_via() { # 인터페이스 이름. 표준 입력: ip -4 route get <주소>
  local line
  read -r line || return 1
  [[ " $line " == *" dev $1 "* && " $line " != *" via "* ]]
}
check_host_path() { # 러너에서 app 주소로 가는 경로가 이 실행의 브리지(br-<네트워크 ID 앞 12자>)에 직결인지
  local address id route
  address=$(app_address) || { log "      app의 내부(사설) 주소를 얻지 못했다"; return 1; }
  id=$(docker network inspect -f '{{.Id}}' "$NETWORK") || return 1
  route=$(ip -4 route get "$address") || { log "      러너의 경로를 조회하지 못했다"; return 2; }
  direct_route_via "br-${id:0:12}" <<<"$route" || { log "      app 주소의 경로가 이 실행의 브리지 직결이 아니다"; return 1; }
}

isolation_checks() { # 이름 접두어
  run_check "${1}네트워크: app·mysql·redis는 이 실행의 internal 브리지 하나에만, 붙은 컨테이너도 그 셋뿐" check_network_layout
  run_check "${1}세 컨테이너에 호스트 포트 게시 없음(실제 상태)" check_no_published_ports
  run_check "${1}세 컨테이너의 IPv4 경로표에 기본·게이트웨이 경로 없음" check_no_default_route
  run_check "${1}러너→app 경로가 app 내부 주소로 가는 이 실행의 브리지 직결" check_host_path
  run_check "${1}app→mysql·redis 내부 TCP 접속" check_internal_tcp
}

# ---------------------------------------------------------------- app identity
check_app_image() { # current|previous
  local cid sha=$PREVIOUS_SHA
  [[ $1 == previous ]] || sha=$CURRENT_SHA
  cid=$(dc ps --all -q app) || return 1
  [[ $(docker inspect -f '{{.Image}}' "$cid") == "$(<"$WORK_DIR/$1.image-id")" ]] \
    && [[ $(docker inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$cid") == "$sha" ]]
}

# ---------------------------------------------------------------- HTTP (응답 본문·헤더는 파일로만 둔다)
request() { # 메서드, 경로, 본문 파일 또는 -, [추가 헤더 파일...]
  local method=$1 path=$2 body=$3 header url; shift 3
  printf 'Content-Type: application/json\n' > "$WORK_DIR/req.headers"
  for header in "$@"; do cat "$header" >> "$WORK_DIR/req.headers" || return 1; done
  local -a args=(-sS --noproxy '*' --max-time 20 -X "$method" -H "@$WORK_DIR/req.headers"
    -D "$WORK_DIR/resp.headers" -o "$WORK_DIR/resp.body" -w '%{http_code}')
  [[ $body == - ]] || args+=(--data-binary "@$body")
  : > "$WORK_DIR/resp.headers"
  : > "$WORK_DIR/resp.body"
  url=$(app_url "$path") || { HTTP_STATUS=000; log "      app 내부 주소를 얻지 못했다: $method $path"; return 1; }
  HTTP_STATUS=$(curl "${args[@]}" "$url") || { HTTP_STATUS=000; log "      요청 실패: $method $path"; return 1; }
}
problem_code() {
  local code
  code=$(jq -r '.code // empty' "$WORK_DIR/resp.body" 2>/dev/null) || code=""
  [[ $code =~ ^[A-Z_]+$ ]] && printf '%s' "$code"
  return 0
}
expect_response() { # 상태, [오류 코드]
  local code; code=$(problem_code)
  [[ $HTTP_STATUS == "$1" && ( -z ${2:-} || $code == "$2" ) ]] \
    || { log "      기대=$1 ${2:-} 실제=$HTTP_STATUS $code"; return 1; }
}

# 세션 파일: <이름>.bearer·.cookie(요청 헤더 한 줄), .sid(Redis 키 확인용). 값은 저장 직후 마스킹하고 출력하지 않는다.
save_session() {
  local name=$1 token line cookie
  token=$(jq -r '.accessToken // empty' "$WORK_DIR/resp.body") || return 1
  line=$(grep -i '^set-cookie: refresh_token=' "$WORK_DIR/resp.headers" | tr -d '\r') || { log "      refresh 쿠키가 없다"; return 1; }
  cookie=${line#*refresh_token=}
  cookie=${cookie%%;*}
  [[ $token =~ ^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$ ]] || { log "      access token이 없거나 형식이 다르다"; return 1; }
  [[ $cookie =~ ^[0-9a-f-]{36}\.[A-Za-z0-9_-]{43}$ ]] || { log "      refresh 쿠키 형식이 다르다"; return 1; }
  mask "$token"
  mask "$cookie"
  [[ $line == *HttpOnly* && $line == *Secure* && $line == *"Path=/api/v1/auth"* ]] || { log "      refresh 쿠키 속성이 다르다"; return 1; }
  printf 'Authorization: Bearer %s\n' "$token" > "$WORK_DIR/$name.bearer"
  printf 'Cookie: refresh_token=%s\n' "$cookie" > "$WORK_DIR/$name.cookie"
  printf '%s' "${cookie%%.*}" > "$WORK_DIR/$name.sid"
}
copy_session() {
  local ext
  for ext in bearer cookie sid; do cp "$WORK_DIR/$1.$ext" "$WORK_DIR/$2.$ext" || return 1; done
}
# 새 자격 증명이 같은 세션(sid)의 것이고 이전 값과 다른지
save_successor() { # 이름
  copy_session "$1" previous-value || return 1
  save_session "$1" || return 1
  cmp -s "$WORK_DIR/$1.sid" "$WORK_DIR/previous-value.sid" \
    && ! cmp -s "$WORK_DIR/$1.cookie" "$WORK_DIR/previous-value.cookie" \
    && ! cmp -s "$WORK_DIR/$1.bearer" "$WORK_DIR/previous-value.bearer"
}

write_accounts() {
  local old new
  old=$(gen_hex); new=$(gen_hex)
  mask "$old"; mask "$new"
  printf '{"email":"%s","password":"%s","nickname":"롤백회원","agreements":{"terms":true,"privacy":true,"marketing":false}}' \
    "$EMAIL" "$old" > "$WORK_DIR/signup.json"
  printf '{"email":"%s","password":"%s"}' "$EMAIL" "$old" > "$WORK_DIR/login-old.json"
  printf '{"email":"%s","password":"%s"}' "$EMAIL" "$new" > "$WORK_DIR/login-new.json"
  printf '{"currentPassword":"%s","newPassword":"%s"}' "$old" "$new" > "$WORK_DIR/change.json"
  printf '{}' > "$WORK_DIR/empty.json"
  printf 'Origin: %s\n' "$ORIGIN" > "$WORK_DIR/origin.header"
}

signup() {
  local id
  request POST /api/v1/members "$WORK_DIR/signup.json" && expect_response 201 || return 1
  id=$(jq -r '.memberId // empty' "$WORK_DIR/resp.body") || return 1
  [[ $id =~ ^[0-9]+$ ]] || return 1
  printf '%s' "$id" > "$WORK_DIR/member-id"
}
login_ok() { # 세션 이름, 본문 파일
  request POST /api/v1/auth/login "$WORK_DIR/$2" && expect_response 200 && save_session "$1"
}
login_rejected() { # 본문 파일
  request POST /api/v1/auth/login "$WORK_DIR/$1" && expect_response 401 AUTH_INVALID_CREDENTIALS
}
me_ok() {
  request GET /api/v1/members/me - "$WORK_DIR/$1.bearer" && expect_response 200 \
    && [[ $(jq -r '.memberId // empty' "$WORK_DIR/resp.body") == "$(<"$WORK_DIR/member-id")" ]]
}
me_rejected() {
  request GET /api/v1/members/me - "$WORK_DIR/$1.bearer" && expect_response 401 AUTH_UNAUTHORIZED
}
refresh_ok() {
  request POST /api/v1/auth/refresh "$WORK_DIR/empty.json" "$WORK_DIR/$1.cookie" "$WORK_DIR/origin.header" \
    && expect_response 200 && save_successor "$1"
}
refresh_rejected() { # 세션 이름, 오류 코드
  request POST /api/v1/auth/refresh "$WORK_DIR/empty.json" "$WORK_DIR/$1.cookie" "$WORK_DIR/origin.header" \
    && expect_response 401 "$2"
}
change_password() { # 세션 이름. 200 + 새 자격 증명(재로그인 요구 응답이 아님)
  request PATCH /api/v1/members/me/password "$WORK_DIR/change.json" "$WORK_DIR/$1.bearer" \
    && expect_response 200 \
    && jq -e '.reauthenticationRequired != true' "$WORK_DIR/resp.body" >/dev/null \
    && save_successor "$1"
}
stale_password_change_rejected() { # 세션 이름. 현재 버전에서 이미 바꾼 옛 비밀번호를 "현재 비밀번호"로 낸다.
  request PATCH /api/v1/members/me/password "$WORK_DIR/change.json" "$WORK_DIR/$1.bearer" \
    && expect_response 400 INVALID_CURRENT_PASSWORD
}
profile_image_route() { # 기대 오류 코드. IMAGE_NOT_FOUND=경로는 있고 내줄 이미지가 없음, RESOURCE_NOT_FOUND=경로 자체가 없음
  request GET "/api/v1/profile-images/$(<"$WORK_DIR/member-id")/$PROBE_FILE" - \
    && expect_response 404 "$1"
}

# ---------------------------------------------------------------- stored state
redis_cmd() { dc exec -T redis redis-cli -e --raw "$@" </dev/null; }
session_version() { # 세션 이름, 기대 authVersion
  local got
  got=$(redis_cmd hget "auth:session:$(<"$WORK_DIR/$1.sid")" authVersion) || return 1
  [[ $got == "$2" ]] || { log "      Redis authVersion: 기대=$2 실제=${got:-없음}"; return 1; }
}
session_absent() { [[ $(redis_cmd exists "auth:session:$(<"$WORK_DIR/$1.sid")") == 0 ]]; }
member_version() { # 기대 auth_version
  local got
  got=$(mysql_app_query "SELECT auth_version FROM member WHERE id = $(<"$WORK_DIR/member-id")") || return 1
  [[ $got == "$1" ]] || { log "      member.auth_version: 기대=$1 실제=$got"; return 1; }
}

# auth:session:*·auth:member:* 의 키·타입·값을 정렬해 돌려준다. 결과는 파이프로 해시만 남긴다(TTL은 줄어드므로 제외).
REDIS_AUTH_DUMP='
local keys = redis.call("KEYS", "auth:session:*")
for _, k in ipairs(redis.call("KEYS", "auth:member:*")) do keys[#keys + 1] = k end
table.sort(keys)
local out = {}
for _, k in ipairs(keys) do
  local kind = redis.call("TYPE", k).ok
  local values = {}
  if kind == "hash" then
    local flat = redis.call("HGETALL", k)
    for i = 1, #flat, 2 do values[#values + 1] = flat[i] .. "=" .. flat[i + 1] end
  elseif kind == "set" then
    values = redis.call("SMEMBERS", k)
  else
    return redis.error_reply("unexpected auth key type")
  end
  table.sort(values)
  out[#out + 1] = k .. " " .. kind .. " " .. table.concat(values, ",")
end
return table.concat(out, "\n")
'

container_identity() { # 서비스, 데이터 경로
  local cid
  cid=$(dc ps --all -q "$1") || return 1
  [[ -n $cid ]] || return 1
  docker inspect -f "{{.Id}} {{.State.StartedAt}}{{range .Mounts}}{{if eq .Destination \"$2\"}} {{.Name}}{{end}}{{end}}" "$cid"
}
# <접두>.identity: mysql·redis의 컨테이너·시작 시각·볼륨, MySQL server_uuid, Redis run_id
snapshot_identity() {
  local out=$1 mysql_id redis_id uuid run_id
  mysql_id=$(container_identity mysql /var/lib/mysql) || return 1
  redis_id=$(container_identity redis /data) || return 1
  uuid=$(mysql_app_query "SELECT @@server_uuid") || return 1
  run_id=$(redis_cmd info server | tr -d '\r' | sed -n 's/^run_id://p') || return 1
  [[ $mysql_id == *" ${PROJECT}_mysql-data" && $redis_id == *" ${PROJECT}_redis-data" && -n $uuid && -n $run_id ]] || return 1
  printf 'mysql %s\nredis %s\nserver_uuid %s\nredis_run_id %s\n' "$mysql_id" "$redis_id" "$uuid" "$run_id" > "$out.identity"
}
snapshot_flyway() {
  mysql_app_query "SELECT installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success FROM flyway_schema_history ORDER BY installed_rank" > "$1.flyway" \
    && [[ -s $1.flyway ]]
}
snapshot_schema() {
  local tables t
  tables=$(mysql_app_query "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() ORDER BY TABLE_NAME") || return 1
  [[ -n $tables ]] || return 1
  : > "$1.schema"
  for t in $tables; do
    [[ $t =~ ^[a-z_]+$ ]] || return 1
    mysql_app_query "SHOW CREATE TABLE \`$t\`" >> "$1.schema" || return 1
  done
}
snapshot_member() { # 합성 회원·동의 행. 비밀번호 해시가 들어 있어 sha256만 남긴다.
  local rows consent
  rows=$(mysql_app_query "SELECT * FROM member ORDER BY id") || return 1
  consent=$(mysql_app_query "SELECT * FROM member_signup_consent ORDER BY 1") || return 1
  [[ -n $rows && -n $consent ]] || return 1
  printf '%s\n%s\n' "$rows" "$consent" | sha256sum > "$1.member"
}
snapshot_redis_auth() {
  local dump
  dump=$(redis_cmd eval "$REDIS_AUTH_DUMP" 0) || return 1
  [[ $dump == *auth:session:* && $dump == *auth:member:* ]] || return 1
  printf '%s\n' "$dump" | sha256sum > "$1.redis-auth"
}
snapshot_persistent() { # 로그인·재발급으로 바뀌지 않아야 하는 것
  snapshot_identity "$1" && snapshot_flyway "$1" && snapshot_schema "$1" && snapshot_member "$1"
}
snapshot_all() { snapshot_persistent "$1" && snapshot_redis_auth "$1"; }
same_snapshot() { # 종류, 접두 A, 접두 B. 차이는 내용 없이 알린다.
  [[ -s $WORK_DIR/$2.$1 && -s $WORK_DIR/$3.$1 ]] || { log "      비교할 스냅숏이 없다: $1"; return 1; }
  cmp -s "$WORK_DIR/$2.$1" "$WORK_DIR/$3.$1"
}

# ---------------------------------------------------------------- deploy (current)
deploy_current() {
  require_tools
  [[ -s $WORK_DIR/current.image-id && -s $WORK_DIR/previous.image-id ]] || die "먼저 build를 실행해야 한다"
  prepare_stack            # 새 가짜 비밀, 이 실행 전용 프로젝트·볼륨. APP_IMAGE=현재 이미지.
  write_isolation
  run_check "compose 해석: 세 서비스가 internal 네트워크 하나에만, 게시 포트 없음" check_compose_isolation
  run_check "Docker Engine 26 이상(internal 네트워크의 외부 DNS 전달 수정 포함)" check_engine_version
  finish_checks "기동 전 격리 구성"
  start_stack
  isolation_checks ""
  run_check "실행 중인 app이 현재 이미지·현재 소스 SHA" check_app_image current
  run_check "Flyway: 저장소의 마이그레이션 버전이 전부·정확히 성공 기록됨" check_flyway_applied
  run_check "actuator 구성요소 db 가 UP" component_health db
  run_check "actuator 구성요소 redis 가 UP" component_health redis
  run_check "현재: 앱 이미지 전달 꺼짐(IMAGE_DELIVERY_BASE_URL 빈 값)" check_image_delivery_disabled
  finish_checks "현재 버전 배포"
}

# ---------------------------------------------------------------- exercise (current: signup, login, M-5)
exercise_current() {
  write_accounts
  run_check "현재: 합성 계정 가입 201" signup
  run_check "현재: 전달이 꺼진 프로필 이미지 경로는 404 IMAGE_NOT_FOUND" profile_image_route IMAGE_NOT_FOUND
  run_check "현재: 로그인 세션 A(비밀번호를 바꿀 기기)" login_ok A login-old.json
  run_check "현재: 로그인 세션 B(변경 뒤 현재 버전에서 재발급 시도)" login_ok B login-old.json
  run_check "현재: 로그인 세션 C(변경 뒤 건드리지 않고 이전 버전에서 재발급 시도)" login_ok C login-old.json
  run_check "현재: 변경 전 A access로 내 정보 200" me_ok A
  run_check "현재: 변경 전 B access 200" me_ok B
  run_check "현재: 변경 전 C access 200" me_ok C
  finish_checks "가입·로그인"

  copy_session A A-before || die "세션 A 복사 실패"
  run_check "현재: M-5 비밀번호 변경 200, 같은 세션의 새 access·refresh" change_password A
  run_check "현재: DB auth_version = 1" member_version 1
  run_check "현재: Redis의 A 세션이 authVersion 1로 승격" session_version A 1
  run_check "현재: 승격된 A access 200" me_ok A
  run_check "현재: 변경 전 A access 거부" me_rejected A-before
  run_check "현재: B access 거부" me_rejected B
  run_check "현재: B 재발급 거부" refresh_rejected B AUTH_UNAUTHORIZED
  run_check "현재: 재발급을 거부한 B 세션이 Redis에서 삭제됨" session_absent B
  run_check "현재: C access 거부" me_rejected C
  run_check "현재: C 세션은 옛 버전(0)으로 Redis에 남아 있음" session_version C 0
  run_check "현재: 옛 비밀번호 로그인 거부" login_rejected login-old.json
  run_check "현재: 새 비밀번호 로그인 세션 D" login_ok D login-new.json
  run_check "현재: D access 200" me_ok D
  run_check "현재: Redis의 D 세션 authVersion 1" session_version D 1
  finish_checks "M-5·세션 전환"
}

# ---------------------------------------------------------------- rollback (app only)
rollback_app() {
  local old_app new_app
  old_app=$(dc ps --all -q app)
  [[ -n $old_app ]] || die "교체할 app 컨테이너가 없다"
  dc stop --timeout 30 app   # 앱 쓰기를 멈춘 상태에서 저장 상태를 기록한다. mysql·redis는 계속 실행한다.
  snapshot_all "$WORK_DIR/before" || die "교체 전 상태를 기록하지 못했다"

  [[ $(grep -c '^APP_IMAGE=' "$STACK_DIR/prod.env") == 1 ]] || die "prod.env의 APP_IMAGE 줄이 하나가 아니다"
  sed -i "s|^APP_IMAGE=.*|APP_IMAGE=$PREVIOUS_IMAGE|" "$STACK_DIR/prod.env"
  log "== app 서비스만 다시 생성: $PREVIOUS_IMAGE (--no-deps)"
  dc up --detach --no-deps --pull never --force-recreate app
  if wait_app_ready; then
    pass "이전 버전 앱 준비 완료: /actuator/health = UP, 대기 중 종료·재시작 없음"
  else
    fail "이전 버전 앱 준비 완료: /actuator/health = UP, 대기 중 종료·재시작 없음"
    finish_checks "이전 버전 재배포"
  fi
  new_app=$(dc ps --all -q app)
  run_check "app 컨테이너가 새로 만들어짐" test "$new_app" != "$old_app"
  run_check "실행 중인 app이 이전 이미지·이전 소스 SHA" check_app_image previous

  snapshot_all "$WORK_DIR/after" || die "교체 후 상태를 기록하지 못했다"
  run_check "같은 MySQL·Redis(컨테이너·시작 시각·볼륨·server_uuid·run_id)" same_snapshot identity before after
  run_check "Flyway 이력 전체 열 불변" same_snapshot flyway before after
  run_check "Flyway 성공 버전이 저장소 마이그레이션과 정확히 일치" check_flyway_applied
  run_check "테이블 정의 불변" same_snapshot schema before after
  run_check "합성 회원·동의 행 불변(해시 비교)" same_snapshot member before after
  run_check "Redis 인증 세션 키·값 불변(해시 비교)" same_snapshot redis-auth before after
  finish_checks "이전 버전 재배포"
}

# ---------------------------------------------------------------- verify (previous)
verify_previous() {
  if wait_app_ready; then
    pass "이전: 앱 헬스 UP"
  else
    fail "이전: 앱 헬스 UP"
    finish_checks "이전 버전 확인"
  fi
  run_check "이전: actuator 구성요소 db 가 UP" component_health db
  run_check "이전: actuator 구성요소 redis 가 UP" component_health redis
  run_check "이전: 실행 중인 app이 이전 이미지·이전 소스 SHA" check_app_image previous
  run_check "이전: app 로그에 prod 프로필 활성화" check_app_prod_profile
  isolation_checks "이전: "

  # 현재 버전이 남긴 저장 상태를 이전 버전이 같게 해석하는지
  run_check "이전: 현재 버전에서 승격된 A access 200" me_ok A
  run_check "이전: 승격된 A 세션 재발급 200(회전)" refresh_ok A
  run_check "이전: 재발급한 A access 200" me_ok A
  run_check "이전: 현재 버전에서 로그인한 D 세션 재발급 200" refresh_ok D
  run_check "이전: 변경 전 A access 거부" me_rejected A-before
  run_check "이전: B access 거부" me_rejected B
  run_check "이전: 옛 버전 C access 거부" me_rejected C
  run_check "이전: 옛 버전 C 재발급 거부" refresh_rejected C AUTH_UNAUTHORIZED
  run_check "이전: 거부한 C 세션이 Redis에서 삭제됨" session_absent C

  run_check "이전: 새 비밀번호 로그인 성공(세션 E)" login_ok E login-new.json
  run_check "이전: E access 200" me_ok E
  run_check "이전: 옛 비밀번호 로그인 거부" login_rejected login-old.json
  run_check "이전: M-5가 이미 바꾼 옛 비밀번호를 현재 비밀번호로 받지 않음(400)" stale_password_change_rejected E
  run_check "이전: 전달이 꺼진 프로필 이미지 경로는 404 IMAGE_NOT_FOUND(이전 버전에도 경로가 있음)" profile_image_route IMAGE_NOT_FOUND

  # M-5 승격이 :used에 넣은 변경 전 refresh를 이전 버전이 재사용으로 판정하는지(A 세션이 닫히므로 마지막에 한다).
  run_check "이전: 변경 전 A refresh는 재사용으로 거부" refresh_rejected A-before AUTH_REFRESH_REUSED
  run_check "이전: 재사용 판정 뒤 A 세션 재발급 거부" refresh_rejected A AUTH_UNAUTHORIZED
  run_check "이전: A 세션이 Redis에서 삭제됨" session_absent A
  run_check "이전: 다른 세션 D는 계속 200" me_ok D

  snapshot_persistent "$WORK_DIR/final" || die "마지막 상태를 기록하지 못했다"
  run_check "마지막: 같은 MySQL·Redis" same_snapshot identity before final
  run_check "마지막: Flyway 이력 전체 열 불변" same_snapshot flyway before final
  run_check "마지막: 테이블 정의 불변" same_snapshot schema before final
  run_check "마지막: 합성 회원·동의 행 불변(M-5 시도 포함)" same_snapshot member before final
  run_check "마지막: DB auth_version = 1" member_version 1
  run_check "마지막: app 컨테이너가 종료·재시작 없이 실행 중" app_container_alive
  finish_checks "이전 버전 확인"
}

# ---------------------------------------------------------------- cleanup
leftovers() { # 이 프로젝트 라벨의 컨테이너·볼륨·네트워크와 이 실행의 앱 이미지 수
  local lbl="label=com.docker.compose.project=$PROJECT" c v n i p
  c=$(docker ps -aq --filter "$lbl") || return 1
  v=$(docker volume ls -q --filter "$lbl") || return 1
  n=$(docker network ls -q --filter "$lbl") || return 1
  i=$(docker image ls -q --filter "reference=$CURRENT_IMAGE") || return 1
  p=$(docker image ls -q --filter "reference=$PREVIOUS_IMAGE") || return 1
  printf '%s\n' "$c" "$v" "$n" "$i" "$p" | grep -c . || true
}

cleanup_run() {
  local left
  cleanup   # deploy-stack-check.sh: 이 PROJECT의 compose 자원, 현재 이미지 태그, STACK_DIR만 지운다.
  set -e    # cleanup이 set +e를 남긴다.
  docker image rm "$PREVIOUS_IMAGE" >/dev/null 2>&1 || true   # 빌드 전에 실패했으면 없다. 아래에서 잔여를 확인한다.
  rm -rf "$WORK_DIR"
  left=$(leftovers) || left=unknown
  [[ $left == 0 ]] || die "정리 후 자원이 남았거나 확인하지 못했다: $left"
  [[ ! -e $WORK_DIR && ! -e $STACK_DIR ]] || die "작업 디렉터리가 남았다"
  log "정리 완료: $PROJECT 의 컨테이너·볼륨·네트워크, 두 앱 이미지 태그, 작업 디렉터리 0개"
}

rollback_usage() { log "사용법: $0 {build|deploy|exercise|rollback|verify|diagnose|cleanup}"; }

rollback_main() {
  # 이전 SHA를 쓰는 단계만 정한다. diagnose·cleanup은 SHA 없이도 돌아야 한다(앞 단계의 선택 실패 뒤에도 정리).
  case "${1:-}" in
    build | rollback | verify) resolve_previous ;;
  esac
  case "${1:-}" in
    build) build_both ;;
    deploy) deploy_current ;;
    exercise) exercise_current ;;
    rollback) rollback_app ;;
    verify) verify_previous ;;
    diagnose) diagnose ;;
    cleanup) cleanup_run ;;
    *) rollback_usage; exit 2 ;;
  esac
}

rollback_main "$@"
