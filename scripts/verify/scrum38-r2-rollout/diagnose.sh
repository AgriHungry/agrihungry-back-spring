#!/usr/bin/env bash
# SCRUM-38 격리 점검의 실패 증거: 이 실행의 compose 컨테이너 로그 끝부분을, 이 실행이 만든 가짜 비밀 값과 토큰을 가린 뒤 출력한다.
# 점검 컨테이너 안에서 run.sh·scenario.sh가 부른다.  사용: bash diagnose.sh [서비스 [줄 수]]
set -euo pipefail

: "${STACK:?}" "${COMPOSE_PROJECT_NAME:?}"
only=${1:-}
lines=${2:-80}

hidden=()
add() { if ((${#1} >= 8)); then hidden+=("$1"); fi; }
for file in "$STACK/deploy/prod.env" "$STACK/deploy/secrets"/prod.env.before-image-* "$STACK/r2.cred"; do
  [[ -f $file ]] || continue
  while IFS= read -r line || [[ -n $line ]]; do
    line=${line%$'\r'}
    line=${line#$'\xef\xbb\xbf'}
    if [[ $line =~ ^[A-Z0-9_]*(PASSWORD|SECRET|KEY|ACCOUNT_ID)[A-Z0-9_]*=(.*)$ ]]; then add "${BASH_REMATCH[2]}"; fi
  done < "$file"
done
for file in "$STACK/deploy/secrets"/mysql_*_password; do
  [[ -f $file ]] || continue
  add "$(<"$file")"
done
# 가릴 값을 하나도 모르면 로그를 내보내지 않는다.
((${#hidden[@]} > 0)) || { echo "diagnose: 가릴 값 목록을 만들지 못해 로그를 출력하지 않는다."; exit 1; }

redact() {
  local line value
  while IFS= read -r line || [[ -n $line ]]; do
    for value in "${hidden[@]}"; do line=${line//"$value"/[REDACTED]}; done
    printf '%s\n' "$line"
  done | sed -E 's/eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+/[REDACTED]/g; s/(refresh_token=)[^;" ]+/\1[REDACTED]/g'
}

filters=(--filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME")
[[ -z $only ]] || filters+=(--filter "label=com.docker.compose.service=$only")
for name in $(docker ps -a "${filters[@]}" --format '{{.Names}}'); do
  printf -- '--- %s (마지막 %s줄, 가짜 비밀 가림)\n' "$name" "$lines"
  docker logs --tail "$lines" "$name" 2>&1 | redact | cut -c1-600
done
