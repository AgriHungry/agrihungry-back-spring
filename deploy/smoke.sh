#!/usr/bin/env bash
# SCRUM-76: 공개 HTTPS 주소를 합성 계정으로 점검한다. 배포 호스트나 점검 PC(bash·curl·jq·openssl)에서 실행한다.
# 사용: bash smoke.sh https://api.agrimate.site https://app.agrimate.site        # 두 번째 값은 CORS_ALLOWED_ORIGINS의 FE origin
# 자격 증명은 실행할 때 만들고 700 임시 디렉터리의 파일로만 curl에 넘기며(명령행·출력에 없음) 끝나면 지운다.
# 만든 합성 계정(…@example.invalid)은 탈퇴 API가 없어 DB에 남는다. 비밀번호를 버리므로 다시 로그인할 수 없다(가이드 7절).
# 마지막 점검은 이 출발지의 가용성 조회 한도(30회/분)를 최대 1분 동안 다 쓴다.
# KAMIS·가격 수집·OAuth·메일 발송은 호출하지 않는다.
set -euo pipefail
umask 077

base=${1:-}
origin=${2:-}
[[ $base =~ ^https?://[^/]+$ && $origin =~ ^https?://[^/]+$ ]] || { echo "사용: bash smoke.sh <API 주소> <FE origin> (끝에 / 없이)" >&2; exit 2; }
for t in curl jq openssl; do command -v "$t" >/dev/null || { echo "필요한 도구 없음: $t" >&2; exit 2; }; done

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"   # curl에는 상대 경로만 넘긴다.

failed=0
STATUS=000
pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1 (HTTP $STATUS)"; failed=1; }
check() { local name=$1; shift; if "$@"; then pass "$name"; else fail "$name"; fi; }

# request 메서드 경로 [curl 인자...]  — 응답 헤더·본문은 파일로만 둔다.
request() {
  local method=$1 path=$2; shift 2
  : > headers; : > body
  STATUS=$(curl -sS --max-time 20 --path-as-is -X "$method" -D headers -o body -w '%{http_code}' "$@" "$base$path") || STATUS=000
}
json_request() { request "$1" "$2" -H 'Content-Type: application/json' "${@:3}"; }
header_value() { tr -d '\r' < headers | awk -v n="$1" 'BEGIN { n = tolower(n) ":" } tolower($1) == n { sub(/^[^:]*: */, ""); print }'; }

printf 'Origin: %s\n' "$origin" > origin.h
printf '{}' > empty.json

health() { request GET /actuator/health; [[ $STATUS == 200 && $(jq -r '.status' body) == UP ]]; }
check "헬스 = UP" health

closed() { request GET "$1"; [[ $STATUS == 404 && ! -s body ]]; }
for path in /swagger-ui.html /swagger-ui/index.html /v3/api-docs /actuator /actuator/info /actuator/env; do
  check "비공개 경로 404(프록시): $path" closed "$path"
done

if [[ $base =~ ^https://([^/:]+)$ ]]; then
  redirect() {
    local out
    out=$(curl -sS --max-time 20 -o /dev/null -w '%{http_code} %{redirect_url}' "http://${BASH_REMATCH[1]}/actuator/health") || return 1
    STATUS=${out%% *}
    [[ $STATUS == 30[18] && ${out#* } == "$base/actuator/health" ]]
  }
  if redirect; then pass "HTTP → HTTPS 리다이렉트"; else fail "HTTP → HTTPS 리다이렉트"; fi
fi

preflight_allowed() {
  request OPTIONS /api/v1/auth/refresh -H @origin.h -H 'Access-Control-Request-Method: POST' -H 'Access-Control-Request-Headers: content-type'
  [[ $STATUS == 200 && $(header_value Access-Control-Allow-Origin) == "$origin" && $(header_value Access-Control-Allow-Credentials) == true ]]
}
preflight_denied() {
  request OPTIONS /api/v1/auth/refresh -H 'Origin: https://evil.example.invalid' -H 'Access-Control-Request-Method: POST'
  [[ $STATUS == 403 && -z $(header_value Access-Control-Allow-Origin) ]]
}
check "CORS 사전 요청: 허용 origin" preflight_allowed
check "CORS 사전 요청: 다른 origin 거부" preflight_denied

# --- 합성 계정 ---
suffix=$(openssl rand -hex 3)
email="smoke-$(date +%s)-$suffix@example.invalid"
password=$(openssl rand -hex 24)
printf '{"email":"%s","password":"%s","nickname":"smoke%s","agreements":{"terms":true,"privacy":true,"marketing":false}}' \
  "$email" "$password" "$suffix" > signup.json
printf '{"email":"%s","password":"%s"}' "$email" "$password" > login.json
printf '{"email":"%s","password":"%s-wrong"}' "$email" "$password" > wrong.json
unset password

# 로그인·재발급 응답에서 access token과 refresh 쿠키를 요청 헤더 파일로 옮긴다.
save_session() {
  local token line
  token=$(jq -r '.accessToken // empty' body) || return 1
  line=$(header_value Set-Cookie | grep '^refresh_token=') || return 1
  [[ -n $token && $line == *HttpOnly* && $line == *Secure* && $line == *SameSite=Lax* && $line == *'Path=/api/v1/auth'* ]] || return 1
  [[ ${line,,} != *domain=* ]] || return 1
  printf 'Authorization: Bearer %s\n' "$token" > bearer.h
  printf 'Cookie: %s\n' "${line%%;*}" > cookie.h
}
signup() { json_request POST /api/v1/members --data-binary @signup.json; [[ $STATUS == 201 ]]; }
wrong_login() { json_request POST /api/v1/auth/login --data-binary @wrong.json; [[ $STATUS == 401 ]]; }
login() { json_request POST /api/v1/auth/login --data-binary @login.json; [[ $STATUS == 200 ]] && save_session; }
me() { request GET /api/v1/members/me -H @bearer.h; [[ $STATUS == "$1" ]]; }
refresh_foreign_origin() {
  json_request POST /api/v1/auth/refresh --data-binary @empty.json -H @cookie.h -H 'Origin: https://evil.example.invalid'
  [[ $STATUS == 403 ]]
}
refresh() { json_request POST /api/v1/auth/refresh --data-binary @empty.json -H @cookie.h -H @origin.h; [[ $STATUS == 200 ]] && save_session; }
logout() { json_request POST /api/v1/auth/logout --data-binary @empty.json -H @cookie.h -H @origin.h -H @bearer.h; [[ $STATUS == 204 ]]; }
refresh_after_logout() { json_request POST /api/v1/auth/refresh --data-binary @empty.json -H @cookie.h -H @origin.h; [[ $STATUS == 401 ]]; }

echo "합성 계정: $email"
check "가입 201" signup
check "틀린 비밀번호 401" wrong_login
check "로그인 200 + refresh 쿠키 속성(HttpOnly·Secure·SameSite=Lax·Path, Domain 없음)" login
check "access token으로 내 정보 200" me 200
check "다른 Origin의 재발급 403" refresh_foreign_origin
check "재발급 200(쿠키 회전)" refresh
check "로그아웃 204" logout
check "로그아웃 뒤 재발급 401" refresh_after_logout

# --- 위조 X-Forwarded-For로 IP 한도를 나눌 수 없는지 ---
# 요청마다 다른 위조 값을 보낸다. 프록시가 덮어쓰면 모두 이 출발지 하나로 세어 429가 나온다. 고정 창 경계를 한 번 넘어도 잡히도록 최대 61회.
forged_headers_share_bucket() {
  local i
  for i in $(seq 1 61); do
    request GET "/api/v1/members/email-availability?email=probe%40example.invalid" \
      -H "X-Forwarded-For: 198.51.100.$i" -H "Forwarded: for=198.51.100.$i" -H "X-Real-IP: 198.51.100.$i"
    [[ $STATUS == 429 ]] && return 0
    [[ $STATUS == 200 ]] || return 1
  done
  return 1
}
check "위조 X-Forwarded-For로 요청 제한을 우회할 수 없음(429)" forged_headers_share_bucket

((failed == 0)) || { echo "smoke: 실패 항목이 있다." >&2; exit 1; }
echo "smoke: 모든 항목 통과."
