#!/usr/bin/env bash
# SCRUM-38: 합성 계정으로 프로필 이미지 업로드 → 공개 표시 → 교체 → 삭제를 공개 API 주소에서 확인한다. 배포 호스트나 점검 PC(bash·curl·jq·openssl·cmp).
# 사용: bash smoke-profile-image.sh https://api.agrimate.site https://app.agrimate.site     # 두 번째 값은 FE origin(CORS 확인)
# 실행하면 실제 저장소에 8x8 PNG 두 개를 올렸다가 앱을 통해 해제·삭제한다. 실패해도 끝낼 때 해제를 시도한다.
# 합성 계정(…@example.invalid)은 탈퇴 API가 없어 DB에 남는다. 비밀번호·토큰은 700 임시 디렉터리에만 두고 출력하지 않는다.
# 마지막에 출력하는 객체 키가 버킷에 남지 않았는지는 API로 알 수 없으므로 R2 콘솔에서 확인한다.
set -euo pipefail
umask 077

base=${1:-}
origin=${2:-}
[[ $base =~ ^https://[^/]+$ && $origin =~ ^https?://[^/]+$ ]] || { echo "사용: bash smoke-profile-image.sh <API https 주소> <FE origin> (끝에 / 없이)" >&2; exit 2; }
for t in curl jq openssl cmp base64; do command -v "$t" >/dev/null || { echo "필요한 도구 없음: $t" >&2; exit 2; }; done

work=$(mktemp -d)
attached=0
keys=()
STATUS=000

# request 메서드 URL [curl 인자...]  — 응답 헤더·본문은 파일로만 둔다.
request() {
  local method=$1 url=$2; shift 2
  : > headers; : > body
  STATUS=$(curl -sS --max-time 60 -X "$method" -D headers -o body -w '%{http_code}' "$@" "$url") || STATUS=000
}
header_value() { tr -d '\r' < headers | awk -v n="$1" 'BEGIN { n = tolower(n) ":" } tolower($1) == n { sub(/^[^:]*: */, ""); print }'; }
problem_code() {
  local code
  code=$(jq -r '.code // empty' body 2>/dev/null) || code=""
  [[ $code =~ ^[A-Z_]+$ ]] && printf '%s' "$code"
  return 0
}

finish() {
  local rc=$?
  set +e
  if ((attached)); then
    request DELETE "$base/api/v1/members/me/profile-image" -H @bearer.h
    if [[ $STATUS == 204 ]]; then echo "정리: 남아 있던 합성 프로필 이미지를 해제했다(204)"
    else echo "정리 실패: 합성 계정에 프로필 이미지가 남아 있을 수 있다(HTTP $STATUS, memberId=${member_id:-?})" >&2; fi
  fi
  if ((${#keys[@]} > 0)); then
    echo "R2 콘솔에서 아래 키가 남지 않았는지 확인한다(해제·교체 뒤 삭제 실패는 앱 로그의 'orphan profile image'로만 남는다):"
    printf '  %s\n' "${keys[@]}"
  fi
  cd / && rm -rf "$work"
  exit "$rc"
}
trap finish EXIT
cd "$work"   # curl에는 상대 경로만 넘긴다.

# 뒤 단계가 앞 단계에 의존하므로 첫 실패에서 멈춘다(정리는 finish가 한다).
check() {
  local name=$1; shift
  if "$@"; then echo "PASS  $name"
  else echo "FAIL  $name (HTTP $STATUS $(problem_code))"; exit 1; fi
}
expect() { # 상태 [오류 코드]
  [[ $STATUS == "$1" && ( -z ${2:-} || $(problem_code) == "$2" ) ]]
}

printf 'iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR42mM4oaGBFTEMLQkAgl1GARdiiXUAAAAASUVORK5CYII=' | base64 -d > red.png
printf 'iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR42mPQCDiBFTEMLQkAGplQAbyoaQ8AAAAASUVORK5CYII=' | base64 -d > blue.png
printf 'this is not an image' > not-image.png
printf 'Origin: %s\n' "$origin" > origin.h

suffix=$(openssl rand -hex 3)
email="smoke-img-$(date +%s)-$suffix@example.invalid"
password=$(openssl rand -hex 24)
printf '{"email":"%s","password":"%s","nickname":"img%s","agreements":{"terms":true,"privacy":true,"marketing":false}}' \
  "$email" "$password" "$suffix" > signup.json
printf '{"email":"%s","password":"%s"}' "$email" "$password" > login.json
unset password
printf '{}' > empty.json

health() { request GET "$base/actuator/health"; expect 200 && [[ $(jq -r '.status' body) == UP ]]; }
signup() { request POST "$base/api/v1/members" -H 'Content-Type: application/json' --data-binary @signup.json; expect 201; }
login() {
  local token line
  request POST "$base/api/v1/auth/login" -H 'Content-Type: application/json' --data-binary @login.json
  expect 200 || return 1
  token=$(jq -r '.accessToken // empty' body) || return 1
  line=$(header_value Set-Cookie | grep '^refresh_token=') || return 1
  [[ -n $token ]] || return 1
  printf 'Authorization: Bearer %s\n' "$token" > bearer.h
  printf 'Cookie: %s\n' "${line%%;*}" > cookie.h
}
me_image_is() { # 기대 URL 또는 null
  request GET "$base/api/v1/members/me" -H @bearer.h
  expect 200 && [[ $(jq -r '.profileImageUrl' body) == "$1" ]]
}
read_member_id() {
  request GET "$base/api/v1/members/me" -H @bearer.h
  expect 200 || return 1
  member_id=$(jq -r '.memberId // empty' body) || return 1
  [[ $member_id =~ ^[0-9]+$ && $(jq -r '.profileImageUrl' body) == null ]]
}
public_image_is() { # 기대 URL 또는 null. 인증 없는 타인 프로필
  request GET "$base/api/v1/members/$member_id"
  expect 200 && [[ $(jq -r '.profileImageUrl' body) == "$1" ]]
}
cors_put_allowed() {
  request OPTIONS "$base/api/v1/members/me/profile-image" -H @origin.h \
    -H 'Access-Control-Request-Method: PUT' -H 'Access-Control-Request-Headers: authorization'
  expect 200 && [[ $(header_value Access-Control-Allow-Origin) == "$origin" ]]
}
upload_rejects_non_image() {
  request PUT "$base/api/v1/members/me/profile-image" -H @bearer.h -F 'file=@not-image.png;type=image/png'
  expect 400 INVALID_IMAGE
}
# 업로드 성공 시 url에 새 앱 전달 URL을 둔다.
upload() { # 파일
  local file_name
  request PUT "$base/api/v1/members/me/profile-image" -H @bearer.h -F "file=@$1;type=image/png"
  expect 200 || return 1
  attached=1
  url=$(jq -r '.profileImageUrl // empty' body) || return 1
  [[ $url == "$base/api/v1/profile-images/$member_id/"* ]] || { echo "      응답 URL이 앱 전달 경로가 아니다: $url"; return 1; }
  file_name=${url##*/}
  [[ $file_name =~ ^[0-9a-f-]{36}\.png$ ]] || return 1
  keys+=("profile-images/$member_id/$file_name")
}
displays() { # URL, 원본 파일. 인증 없이 받아 바이트·헤더를 비교한다.
  request GET "$1" -H @origin.h
  expect 200 || return 1
  cmp -s body "$2" || { echo "      받은 바이트가 올린 파일과 다르다"; return 1; }
  [[ $(header_value Content-Type) == image/png ]] || return 1
  [[ $(header_value Cache-Control) == "public, no-cache" ]] || return 1
  [[ $(header_value X-Content-Type-Options) == *nosniff* ]] || return 1
  [[ $(header_value Cross-Origin-Resource-Policy) == cross-origin ]] || return 1
  etag=$(header_value ETag)
  [[ -n $etag ]]
}
revalidates() { # URL
  request GET "$1" -H "If-None-Match: $etag"
  expect 304
}
gone() { request GET "$1"; expect 404 IMAGE_NOT_FOUND; }
detach() {
  request DELETE "$base/api/v1/members/me/profile-image" -H @bearer.h
  expect 204 || return 1
  attached=0
}
logout() {
  request POST "$base/api/v1/auth/logout" -H 'Content-Type: application/json' --data-binary @empty.json -H @cookie.h -H @origin.h -H @bearer.h
  expect 204
}

echo "합성 계정: $email"
check "헬스 = UP" health
check "가입 201" signup
check "로그인 200" login
check "내 정보: 이미지 없음" read_member_id
echo "      memberId=$member_id"
check "CORS 사전 요청: FE origin의 PUT 허용" cors_put_allowed
check "이미지가 아닌 파일 400 INVALID_IMAGE" upload_rejects_non_image
check "업로드 200 + 앱 전달 URL" upload red.png
first=$url
check "표시: 인증 없이 200, 같은 바이트·image/png·보안 헤더" displays "$first" red.png
check "재검증 304(ETag)" revalidates "$first"
check "내 프로필의 URL" me_image_is "$first"
check "타인 프로필의 URL" public_image_is "$first"
check "교체 업로드 200 + 새 URL" upload blue.png
second=$url
check "새 URL은 다르다" test "$second" != "$first"
check "교체 뒤 이전 URL 404 IMAGE_NOT_FOUND" gone "$first"
check "새 URL 표시 200" displays "$second" blue.png
check "해제 204" detach
check "해제 뒤 URL 404 IMAGE_NOT_FOUND" gone "$second"
check "내 프로필: 이미지 없음" me_image_is null
check "타인 프로필: 이미지 없음" public_image_is null
check "로그아웃 204" logout
echo "smoke-profile-image: 모든 항목 통과."
