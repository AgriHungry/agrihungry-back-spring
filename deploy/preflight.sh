#!/usr/bin/env bash
# SCRUM-76: Caddy를 처음 띄우기 전에 배포 호스트에서 실행하는 읽기 전용 점검. DNS가 맞지 않은 채 인증서 발급을 반복하면 CA 한도에 걸린다.
# 사용: bash preflight.sh <이 호스트의 공인 IPv4> [호스트 이름]
# 필요: dig(bind9-dnsutils), ss, ip. 비밀 값은 읽어 출력하지 않는다(prod.env는 키 이름과 비어 있는지만 본다).
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

expected=${1:-}
host=${2:-api.agrimate.site}
[[ $expected =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || { echo "사용: bash preflight.sh <공인 IPv4> [호스트 이름]" >&2; exit 2; }
for t in dig ss ip; do command -v "$t" >/dev/null || { echo "필요한 도구 없음: $t" >&2; exit 2; }; done

failed=0
pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; failed=1; }

# --- DNS: 권한 서버와 공개 리졸버 모두 A가 정확히 이 IP 하나, AAAA 없음 ---
zone=${host#*.}
auth=$(dig +short +time=3 +tries=2 NS "$zone" | head -n1) || auth=""
[[ -n $auth ]] || fail "DNS: $zone 의 권한 서버를 찾지 못했다"
for server in ${auth:+"$auth"} 1.1.1.1 8.8.8.8 168.126.63.1; do
  if ! a=$(dig +short +time=3 +tries=2 A "$host" "@$server") || ! aaaa=$(dig +short +time=3 +tries=2 AAAA "$host" "@$server"); then
    fail "DNS @$server: 조회 실패"
    continue
  fi
  if [[ $a == "$expected" && -z $aaaa ]]; then
    pass "DNS @$server: $host A = $expected, AAAA 없음"
  else
    fail "DNS @$server: A=[${a//$'\n'/ }] AAAA=[${aaaa//$'\n'/ }] (기대 A=$expected, AAAA 없음)"
  fi
done

# --- 80/443: 이 스택의 caddy 말고 다른 프로세스가 쓰고 있지 않은지 ---
caddy_running=$(docker ps --quiet --filter label=com.docker.compose.project=agrihungry --filter label=com.docker.compose.service=caddy)
for port in 80 443; do
  listeners=$(ss -ltnH "sport = :$port")
  if [[ -z $listeners ]]; then pass "포트 $port 비어 있음"
  elif [[ -n $caddy_running ]]; then pass "포트 $port 사용 중(이 스택의 caddy가 실행 중)"
  else fail "포트 $port 를 다른 프로세스가 쓰고 있다(sudo ss -ltnp 'sport = :$port')"; fi
done

# --- edge 서브넷 충돌: 이 스택의 브리지가 아닌 경로가 10.213.80.0/29를 덮으면 안 된다 ---
clash=$(ip -4 route show to match 10.213.80.2/32 | grep -v '^default' | grep -Ev '^10\.213\.80\.0/29 dev br-' || true)
if [[ -z $clash ]]; then pass "edge 서브넷 10.213.80.0/29와 겹치는 경로 없음"
else fail "edge 서브넷과 겹치는 경로: $clash"; fi

# --- prod.env ---
if [[ -f prod.env ]]; then
  if [[ $(stat -c %a prod.env) == 600 ]]; then pass "prod.env 권한 600"; else fail "prod.env 권한이 600이 아니다"; fi
  bad=$(grep -Eo '^(APP_AUTH_[A-Z0-9_]*|AUTH_COOKIE_SECURE|SERVER_FORWARD_HEADERS_STRATEGY|MYSQL_ROOT[A-Z0-9_]*|MYSQL_BACKUP[A-Z0-9_]*|SPRING_APPLICATION_JSON|MANAGEMENT_[A-Z0-9_]*)=' prod.env || true)
  if [[ -z $bad ]]; then pass "prod.env에 금지한 override 키 없음"
  else fail "prod.env에 두면 안 되는 키: ${bad//$'\n'/ }"; fi
  if grep -qx 'SPRING_PROFILES_ACTIVE=prod' prod.env; then pass "prod 프로필"; else fail "SPRING_PROFILES_ACTIVE=prod 가 아니다"; fi
  if bash dc.sh config --quiet; then pass "compose 해석(필수 값 채움)"; else fail "compose 해석 실패"; fi
else
  fail "prod.env가 없다(init-env.sh 먼저)"
fi

((failed == 0)) || { echo "preflight: 실패 항목이 있다. caddy를 띄우지 않는다." >&2; exit 1; }
echo "preflight: 모든 항목 통과. 인바운드 80/443(보안 그룹)은 호스트 안에서 확인할 수 없으므로 외부에서 따로 확인한다."
