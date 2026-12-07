#!/usr/bin/env bash
# SCRUM-38: 프로필 이미지 R2(비공개 버킷 + 앱 전달) 설정을 prod.env에 넣고 점검한다. 비밀 값은 어떤 경로로도 출력하지 않는다.
# 절차: docs/deployment/SCRUM-38-r2-profile-image-rollout.md
#
#   bash image-env.sh apply <자격 파일>   # prod.env를 secrets/에 백업한 뒤 이미지 설정을 넣고 check를 실행한다
#   bash image-env.sh check              # prod.env 점검(읽기 전용)
#   bash image-env.sh check-container    # 실행 중인 app 컨테이너에 값이 전달됐는지(읽기 전용)
#
# 자격 파일: 권한 600 또는 400. KEY=VALUE 줄만(빈 줄·# 주석 줄 허용).
#   필수 R2_ACCOUNT_ID, R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY / 선택 R2_ENDPOINT(관할 구역 엔드포인트를 쓸 때만)
# 배포 디렉터리(prod.env·dc.sh가 있는 곳)는 기본이 이 파일의 디렉터리다. 다른 곳에 복사해 쓰면 DEPLOY_DIR로 지정한다.
# 게시글 이미지는 이 단계에서 켜지 않는다(POST_IMAGE_STORAGE=none).
set -euo pipefail
umask 077

BUCKET=agrimate-asset
CRED_KEYS=(R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_ENDPOINT)

die() { echo "image-env: $*" >&2; exit 1; }
usage() { echo "사용: bash image-env.sh {apply <자격 파일>|check|check-container}" >&2; exit 2; }

failed=0
pass() { echo "PASS  $1"; }
fail() { echo "FAIL  $1"; failed=1; }

command=${1:-}
credential_file=""
case $command in
  apply) [[ $# == 2 ]] || usage; [[ -f $2 ]] || die "자격 파일이 없다"; credential_file=$(cd "$(dirname "$2")" && pwd)/$(basename "$2") ;;
  check | check-container) [[ $# == 1 ]] || usage ;;
  *) usage ;;
esac
cd "${DEPLOY_DIR:-$(dirname "${BASH_SOURCE[0]}")}"
[[ -f prod.env ]] || die "prod.env가 없다(DEPLOY_DIR 확인): $(pwd)"

# prod.env에서 KEY의 줄 수와 마지막 값. 값은 변수로만 다루고 출력하지 않는다.
count_of() { grep -c "^$1=" prod.env || true; }
value_of() {
  local line value=""
  while IFS= read -r line || [[ -n $line ]]; do
    line=${line%$'\r'}
    [[ $line == "$1="* ]] && value=${line#*=}
  done < prod.env
  printf '%s' "$value"
}
# compose env_file이 다르게 해석할 수 있는 문자(공백·따옴표·$·#·역슬래시)가 없는 비어 있지 않은 값
plain() { [[ -n $1 && $1 != *[[:space:]\$\"\'\#\\]* ]]; }
valid_endpoint() { [[ $1 =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ ]]; }

expected_origin() {
  local host
  host=$(value_of API_SITE_ADDRESS)
  [[ $host =~ ^[A-Za-z0-9.-]+$ ]] || return 1
  printf 'https://%s' "$host"
}

expect_exact() { # 키, 기대값(비밀이 아닌 값만)
  if [[ $(count_of "$1") == 1 && $(value_of "$1") == "$2" ]]; then pass "$1=$2"
  else fail "$1: 정확히 한 줄이며 값이 '$2'여야 한다(현재 줄 수 $(count_of "$1"))"; fi
}
expect_present() { # 비밀 키: 존재와 안전한 문자만 본다
  if [[ $(count_of "$1") == 1 ]] && plain "$(value_of "$1")"; then pass "$1 입력됨"
  else fail "$1: 정확히 한 줄이며 비어 있지 않고 공백·따옴표·\$·#·\\ 가 없어야 한다"; fi
}

check_file() {
  local origin endpoint bad
  if [[ $(stat -c %a prod.env) == 600 ]]; then pass "prod.env 권한 600"; else fail "prod.env 권한이 600이 아니다"; fi
  origin=$(expected_origin) || die "prod.env의 API_SITE_ADDRESS가 호스트 이름이 아니다"
  expect_exact IMAGE_STORAGE r2
  expect_exact POST_IMAGE_STORAGE none
  expect_exact R2_BUCKET "$BUCKET"
  expect_exact IMAGE_DELIVERY_BASE_URL "$origin"
  if [[ -z $(value_of COMMUNITY_IMAGE_BASE_URL) ]]; then pass "COMMUNITY_IMAGE_BASE_URL 비어 있음"
  else fail "COMMUNITY_IMAGE_BASE_URL은 비워야 한다(앱 전달과 함께 주면 기동 거부)"; fi
  endpoint=$(value_of R2_ENDPOINT)
  if [[ -z $endpoint ]]; then
    if [[ $(count_of R2_ACCOUNT_ID) == 1 && $(value_of R2_ACCOUNT_ID) =~ ^[0-9a-fA-F]{32}$ ]]; then pass "R2_ACCOUNT_ID 형식(32자리 16진수)"
    else fail "R2_ACCOUNT_ID: 32자리 16진수가 필요하다(또는 R2_ENDPOINT)"; fi
  elif valid_endpoint "$endpoint"; then pass "R2_ENDPOINT 형식(https, 경로 없음)"
  else fail "R2_ENDPOINT는 https://호스트 형식이어야 한다"; fi
  expect_present R2_ACCESS_KEY_ID
  expect_present R2_SECRET_ACCESS_KEY
  # Spring의 relaxed binding으로 위 설정을 덮는 이름. APP_IMAGE(compose의 이미지 참조)는 해당하지 않는다.
  # 예외 하나: APP_COMMUNITY_ITEMSOURCE=price-catalog(SCRUM-82, 게시글 품목을 가격 카탈로그에서 읽는다). 정확히 한 줄이고 그 값일 때만 허용한다.
  bad=$(grep -Eo '^(APP_IMAGE_[A-Z0-9_]*|APP_IMAGEDELIVERY[A-Z0-9_]*|APP_COMMUNITY[A-Z0-9_]*|APP_POSTIMAGE[A-Z0-9_]*|APP_POST_IMAGE[A-Z0-9_]*|SPRING_APPLICATION_JSON)=' prod.env     | grep -vx 'APP_COMMUNITY_ITEMSOURCE=' || true)
  if [[ $(count_of APP_COMMUNITY_ITEMSOURCE) != 0 ]]; then
    if [[ $(count_of APP_COMMUNITY_ITEMSOURCE) == 1 && $(value_of APP_COMMUNITY_ITEMSOURCE) == price-catalog ]]; then pass "APP_COMMUNITY_ITEMSOURCE=price-catalog"
    else fail "APP_COMMUNITY_ITEMSOURCE는 정확히 한 줄이며 값이 'price-catalog'여야 한다(끄려면 줄을 지운다)"; fi
  fi
  if [[ -z $bad ]]; then pass "이미지 설정을 덮는 override 키 없음"
  else fail "prod.env에서 지워야 하는 키: ${bad//$'\n'/ }"; fi
}

apply_credentials() {
  local mode line number=0 key origin backup tmp
  declare -A cred=() seen=()
  mode=$(stat -c %a "$credential_file")
  [[ $mode == 600 || $mode == 400 ]] || die "자격 파일 권한이 600 또는 400이어야 한다(현재 $mode)"
  [[ -d secrets ]] || die "secrets/ 디렉터리가 없다(백업 위치)"
  origin=$(expected_origin) || die "prod.env의 API_SITE_ADDRESS가 호스트 이름이 아니다"

  # 오류 메시지에는 줄 번호와 허용된 키 이름만 넣는다. 잘못 붙여 넣은 줄 자체가 비밀일 수 있다.
  while IFS= read -r line || [[ -n $line ]]; do
    number=$((number + 1))
    line=${line%$'\r'}
    ((number > 1)) || line=${line#$'\xef\xbb\xbf'}
    [[ -n $line && $line != '#'* ]] || continue
    key=${line%%=*}
    [[ $line == *=* && " ${CRED_KEYS[*]} " == *" $key "* ]] || die "자격 파일 ${number}번째 줄: 허용하지 않는 형식 또는 키"
    [[ ! -v cred[$key] ]] || die "자격 파일에 $key 가 두 번 있다"
    cred[$key]=${line#*=}
  done < "$credential_file"

  for key in R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY; do
    plain "${cred[$key]:-}" || die "$key 가 없거나 비었거나 허용하지 않는 문자가 있다"
  done
  if [[ -n ${cred[R2_ENDPOINT]:-} ]]; then
    valid_endpoint "${cred[R2_ENDPOINT]}" || die "R2_ENDPOINT는 https://호스트 형식이어야 한다"
    [[ -z ${cred[R2_ACCOUNT_ID]:-} ]] || plain "${cred[R2_ACCOUNT_ID]}" || die "R2_ACCOUNT_ID에 허용하지 않는 문자가 있다"
  else
    [[ ${cred[R2_ACCOUNT_ID]:-} =~ ^[0-9a-fA-F]{32}$ ]] || die "R2_ACCOUNT_ID는 32자리 16진수여야 한다"
  fi

  declare -A next=(
    [IMAGE_STORAGE]=r2
    [POST_IMAGE_STORAGE]=none
    [IMAGE_DELIVERY_BASE_URL]=$origin
    [COMMUNITY_IMAGE_BASE_URL]=""
    [R2_BUCKET]=$BUCKET
    [R2_ACCOUNT_ID]=${cred[R2_ACCOUNT_ID]:-}
    [R2_ACCESS_KEY_ID]=${cred[R2_ACCESS_KEY_ID]}
    [R2_SECRET_ACCESS_KEY]=${cred[R2_SECRET_ACCESS_KEY]}
    [R2_ENDPOINT]=${cred[R2_ENDPOINT]:-}
  )

  backup="secrets/prod.env.before-image-$(date -u +%Y%m%dT%H%M%SZ)"
  [[ ! -e $backup ]] || die "백업 파일이 이미 있다: $backup (잠시 뒤 다시 실행)"
  cp prod.env "$backup"
  chmod 600 "$backup"

  tmp=secrets/prod.env.tmp
  trap 'rm -f secrets/prod.env.tmp' EXIT
  : > "$tmp"
  # 값은 bash 내장 printf로만 쓴다(다른 프로세스의 명령행 인자에 비밀이 나타나지 않는다).
  while IFS= read -r line || [[ -n $line ]]; do
    line=${line%$'\r'}
    if [[ $line =~ ^([A-Z][A-Z0-9_]*)= ]] && [[ -v next[${BASH_REMATCH[1]}] ]]; then
      key=${BASH_REMATCH[1]}
      [[ -v seen[$key] ]] && continue
      printf '%s=%s\n' "$key" "${next[$key]}" >> "$tmp"
      seen[$key]=1
    else
      printf '%s\n' "$line" >> "$tmp"
    fi
  done < prod.env
  for key in "${!next[@]}"; do
    [[ -v seen[$key] ]] || printf '%s=%s\n' "$key" "${next[$key]}" >> "$tmp"
  done
  chmod 600 "$tmp"
  mv "$tmp" prod.env
  echo "image-env: prod.env를 갱신했다(값은 출력하지 않는다). 이전 파일: $(pwd)/$backup"
}

# SC2016: 작은따옴표 안의 $는 컨테이너 셸에서 확장한다(값을 호스트로 가져오지 않는다).
# shellcheck disable=SC2016
check_container() {
  local origin
  origin=$(expected_origin) || die "prod.env의 API_SITE_ADDRESS가 호스트 이름이 아니다"
  # 컨테이너 안에서 판정만 하고 값은 내보내지 않는다.
  in_app() { bash dc.sh exec -T app sh -c "$1" sh "${@:2}" < /dev/null; }
  if ! in_app true; then die "app 컨테이너에서 명령을 실행하지 못했다"; fi
  in_app_check() { local name=$1; shift; if in_app "$@"; then pass "컨테이너: $name"; else fail "컨테이너: $name"; fi; }
  in_app_check "IMAGE_STORAGE=r2" 'test "${IMAGE_STORAGE-}" = r2'
  in_app_check "POST_IMAGE_STORAGE=none" 'test "${POST_IMAGE_STORAGE-}" = none'
  in_app_check "R2_BUCKET=$BUCKET" 'test "${R2_BUCKET-}" = "$1"' "$BUCKET"
  in_app_check "IMAGE_DELIVERY_BASE_URL=$origin" 'test "${IMAGE_DELIVERY_BASE_URL-}" = "$1"' "$origin"
  in_app_check "COMMUNITY_IMAGE_BASE_URL 비어 있음" 'test -z "${COMMUNITY_IMAGE_BASE_URL-}"'
  in_app_check "R2_ACCOUNT_ID 또는 R2_ENDPOINT 전달됨" 'test -n "${R2_ACCOUNT_ID-}${R2_ENDPOINT-}"'
  in_app_check "R2_ACCESS_KEY_ID 전달됨" 'test -n "${R2_ACCESS_KEY_ID-}"'
  in_app_check "R2_SECRET_ACCESS_KEY 전달됨" 'test -n "${R2_SECRET_ACCESS_KEY-}"'
}

case $command in
  apply) apply_credentials; check_file ;;
  check) check_file ;;
  check-container) check_container ;;
esac
((failed == 0)) || { echo "image-env: 실패 항목이 있다." >&2; exit 1; }
echo "image-env: 모든 항목 통과."
