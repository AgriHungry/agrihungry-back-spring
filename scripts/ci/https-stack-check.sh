#!/usr/bin/env bash
# SCRUM-76: GitHub-hosted runner 전용 공개 HTTPS 계층 점검. 로컬·운영 호스트에서 실행하지 않는다.
# (.github/workflows/https-stack-check.yml이 단계별로 호출한다.)
#
# 하는 일: deploy/compose.prod.yaml + compose.https.yaml을 가짜 값으로 띄우고(사이트 주소 localhost → Caddy 내부 CA, 외부 ACME 없음),
#   deploy/smoke.sh(합성 계정·비공개 경로·CORS·쿠키·위조 헤더)와 신뢰 프록시 경계(edge 구성원·주소, 출발지별 한도 분리, 비신뢰 직접 접속)를 확인한다.
# 하지 않는 일: 실제 도메인·공개 인증서 발급·운영 서버·실제 자격 증명·R2·OAuth·KAMIS 사용.
# 보여 주지 않는 것: 외부 클라이언트의 출발지 주소가 EC2에서 보존되는지, 보안 그룹, DNS, Let's Encrypt 발급.
# SC2016: 작은따옴표 안의 $는 컨테이너 셸에서 확장하려는 것이다.
# shellcheck disable=SC2016

[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted ]] \
  || { echo "::error::GitHub-hosted runner 전용이다. 다른 환경에서는 실행하지 않는다." >&2; exit 2; }

# shellcheck source=scripts/ci/deploy-stack-check.sh
source "$(dirname "${BASH_SOURCE[0]}")/deploy-stack-check.sh"   # set -Eeuo pipefail, umask 077 포함

RUN_KEY="${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT:-1}"
PROJECT="agrihungry-https-$RUN_KEY"
[[ $PROJECT =~ ^agrihungry-https-[0-9]+-[0-9]+$ ]] || die "프로젝트 이름 형식 오류"
STACK_DIR="$RUNNER_TEMP/$PROJECT"
# shellcheck disable=SC2034  # source한 스크립트의 build_image·write_env·cleanup이 쓴다.
IMAGE="agrihungry-be:https-$RUN_KEY"
ORIGIN=https://app.agrimate.site   # prod.env.example의 CORS_ALLOWED_ORIGINS
CLIENT_IMAGE=curlimages/curl:8.11.1
EDGE="${PROJECT}_edge"
CADDY_IP=10.213.80.2
APP_IP=10.213.80.3
PROBE="/api/v1/members/email-availability?email=probe%40example.invalid"

# deploy-stack-check.sh의 dc()를 대신한다: HTTPS 덮어쓰기 파일이 복사돼 있으면 함께 읽는다.
dc() {
  local -a files=(-f "$STACK_DIR/compose.prod.yaml")
  [[ ! -f $STACK_DIR/compose.https.yaml ]] || files+=(-f "$STACK_DIR/compose.https.yaml")
  docker compose -p "$PROJECT" --env-file "$STACK_DIR/prod.env" "${files[@]}" "$@"
}

prepare_https() {
  prepare_stack
  cp deploy/compose.https.yaml deploy/Caddyfile "$STACK_DIR/"
  chmod 644 "$STACK_DIR/Caddyfile"
  [[ $(grep -c '^API_SITE_ADDRESS=' "$STACK_DIR/prod.env") == 1 ]] || die "prod.env의 API_SITE_ADDRESS 줄이 하나가 아니다"
  sed -i 's|^API_SITE_ADDRESS=.*|API_SITE_ADDRESS=localhost|' "$STACK_DIR/prod.env"
  dc config --quiet
}

start_https() {
  dc pull --quiet caddy
  docker pull --quiet "$CLIENT_IMAGE"
  start_stack
  local i
  for i in $(seq 1 60); do
    if dc cp caddy:/data/caddy/pki/authorities/local/root.crt "$STACK_DIR/caddy-root.crt" >/dev/null 2>&1 \
      && curl -fsS --max-time 5 --cacert "$STACK_DIR/caddy-root.crt" https://localhost/actuator/health >/dev/null 2>&1; then
      log "Caddy HTTPS 준비 완료(시도 $i)"
      return 0
    fi
    sleep 2
  done
  die "Caddy HTTPS가 준비되지 않았다"
}

container_of() { dc ps --all -q "$1"; }
check_app_trust_env() {
  [[ $(dc exec -T app printenv AUTH_TRUSTED_PROXIES) == "$CADDY_IP/32" ]] \
    && [[ $(dc exec -T app printenv SERVER_FORWARD_HEADERS_STRATEGY) == none ]]
}
check_edge_members() {
  local expected actual
  expected=$(for s in app caddy; do docker inspect -f '{{.Id}}' "$(container_of "$s")"; done | LC_ALL=C sort)
  actual=$(docker network inspect -f '{{range $id, $c := .Containers}}{{println $id}}{{end}}' "$EDGE" | sed '/^$/d' | LC_ALL=C sort)
  [[ $actual == "$expected" ]] \
    && [[ $(docker inspect -f "{{(index .NetworkSettings.Networks \"$EDGE\").IPAddress}}" "$(container_of caddy)") == "$CADDY_IP" ]] \
    && [[ $(docker inspect -f "{{(index .NetworkSettings.Networks \"$EDGE\").IPAddress}}" "$(container_of app)") == "$APP_IP" ]]
}

host_status() { curl -sS --max-time 10 -o /dev/null -w '%{http_code}' --cacert "$STACK_DIR/caddy-root.crt" "https://localhost$PROBE"; }
# edge에 잠깐 붙는 별도 출발지. 시험용으로만 붙이며 운영에서는 이 네트워크에 다른 컨테이너를 두지 않는다.
other_source() { docker run --rm --pull never --network "$EDGE" "$@"; }

# 1) 러너(호스트) 출발지의 한도를 Caddy 경유로 다 쓴다. 2) 다른 출발지는 Caddy 경유로 200. 3) 러너는 여전히 429(같은 창임을 확인).
# Caddy가 헤더를 넘기고 app이 믿지 않았다면 둘은 Caddy 주소 하나로 합쳐져 2)가 429가 된다. 고정 창 경계에 걸리면 한 번 다시 한다.
separate_buckets_once() {
  local i st=000
  for i in $(seq 1 61); do st=$(host_status) || return 1; [[ $st != 429 ]] || break; done
  [[ $st == 429 ]] || return 1
  st=$(other_source -i --entrypoint sh "$CLIENT_IMAGE" -c \
    'cat > /tmp/ca.crt && curl -sS --max-time 10 -o /dev/null -w "%{http_code}" --cacert /tmp/ca.crt --resolve "localhost:443:$1" "https://localhost$2"' \
    sh "$CADDY_IP" "$PROBE" < "$STACK_DIR/caddy-root.crt") || return 1
  [[ $st == 200 ]] || { log "      다른 출발지: 기대=200 실제=$st"; return 1; }
  [[ $(host_status) == 429 ]]
}
check_separate_buckets() { separate_buckets_once || { sleep 61; separate_buckets_once; }; }

# 비신뢰 출발지(edge의 다른 컨테이너, 호스트 loopback)가 app에 직접 붙어 요청마다 다른 X-Forwarded-For를 보내도 429에 닿아야 한다.
check_untrusted_container() {
  other_source --entrypoint sh "$CLIENT_IMAGE" -c \
    'i=0; while [ $i -lt 61 ]; do i=$((i+1)); s=$(curl -sS --max-time 10 -o /dev/null -w "%{http_code}" -H "X-Forwarded-For: 203.0.113.$i" "http://$1:8080$2") || exit 1; [ "$s" != 429 ] || exit 0; done; exit 1' \
    sh "$APP_IP" "$PROBE"
}
check_untrusted_loopback() {
  local i st
  for i in $(seq 1 61); do
    st=$(curl -sS --max-time 10 -o /dev/null -w '%{http_code}' -H "X-Forwarded-For: 192.0.2.$i" "http://127.0.0.1:8080$PROBE") || return 1
    [[ $st != 429 ]] || return 0
  done
  return 1
}
check_logs_redacted() {
  local logs
  logs=$(dc logs --no-color --no-log-prefix caddy 2>&1)
  grep -q 'REDACTED' <<<"$logs" && ! grep -Eq 'probe%40|smoke-[0-9]+-[0-9a-f]+|refresh_token=' <<<"$logs"
}

verify_https() {
  run_check "app의 신뢰 프록시 = Caddy 고정 주소 /32, forward-headers none" check_app_trust_env
  run_check "edge 네트워크에는 app·caddy 둘만, 고정 주소" check_edge_members
  run_check "smoke.sh: HTTPS·비공개 경로·CORS·합성 계정·위조 헤더" \
    env "CURL_CA_BUNDLE=$STACK_DIR/caddy-root.crt" bash deploy/smoke.sh https://localhost "$ORIGIN"
  run_check "Caddy 경유: 출발지가 다르면 한도가 따로 셈(XFF 신뢰 동작)" check_separate_buckets
  run_check "app 직접 접속(다른 컨테이너): 위조 XFF로 우회 불가" check_untrusted_container
  run_check "app 직접 접속(호스트 127.0.0.1:8080): 위조 XFF로 우회 불가" check_untrusted_loopback
  run_check "Caddy 로그에 쿼리·계정·쿠키가 남지 않음" check_logs_redacted
  ((FAILED == 0)) || die "HTTPS 점검 실패 항목이 있다(위 FAIL 줄)"
}

diagnose_https() {
  diagnose
  [[ -f $STACK_DIR/prod.env ]] && dc logs --no-color --tail 60 caddy 2>&1 || true
}

case "${1:-}" in
  build) require_tools; build_image ;;
  prepare) prepare_https ;;
  start) start_https ;;
  verify) verify_https ;;
  diagnose) diagnose_https ;;
  cleanup) cleanup ;;
  *) echo "사용법: $0 {build|prepare|start|verify|diagnose|cleanup}"; exit 2 ;;
esac
