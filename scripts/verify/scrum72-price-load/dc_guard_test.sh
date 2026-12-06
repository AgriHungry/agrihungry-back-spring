#!/usr/bin/env bash
# SCRUM-72: deploy/dc.sh의 `config` 비밀 출력 방지 검사 시험(Git Bash·Linux). docker는 PATH의 대역으로 바꾸므로 데몬·compose 파일·prod.env가 필요 없다.
# 대역은 받은 인자를 적기만 한다. 실제 compose 해석은 확인하지 않는다.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
repo=$(cd "$here/../../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

mkdir "$work/bin"
cat > "$work/bin/docker" <<'STUB'
#!/usr/bin/env bash
echo "STUB-DOCKER $*"
STUB
chmod +x "$work/bin/docker"
export PATH="$work/bin:$PATH"
[[ $(command -v docker) == "$work/bin/docker" ]] || { echo "docker 대역이 PATH 앞에 오지 않는다." >&2; exit 2; }

failed=0
passed=0
run() { status=0; bash "$repo/deploy/dc.sh" "$@" > "$work/out" 2>&1 || status=$?; }
report() { # report <판정 0|1> <설명>
  if [[ $1 == 0 ]]; then echo "PASS  $2"; passed=$((passed + 1)); else echo "FAIL  $2 (exit $status)"; cat "$work/out"; failed=1; fi
}
blocked() { # 종료 코드 2이고 docker를 부르지 않는다.
  run "$@"
  local ok=0
  [[ $status == 2 ]] && ! grep -q STUB-DOCKER "$work/out" || ok=1
  report "$ok" "거부: $*"
}
allowed() { # 받은 인자를 바꾸지 않고 docker에 넘긴다.
  run "$@"
  local ok=0
  [[ $status == 0 && $(< "$work/out") == "STUB-DOCKER compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml${*:+ $*}" ]] || ok=1
  report "$ok" "통과: $*"
}

blocked config
blocked config app
blocked convert
blocked -f compose.price-load.yaml config
blocked --file compose.price-load.yaml config
blocked --file=compose.price-load.yaml config
blocked -fcompose.price-load.yaml config
blocked -f compose.price-load-once.yaml config
blocked --profile price-load-once -f compose.price-load-once.yaml config
blocked --profile p -f x config
blocked -p name --env-file other.env --project-directory . config
blocked --ansi never --progress plain --parallel 1 config
blocked --dry-run --compatibility config
blocked -f x config --format json
blocked -f x config -q
# 전역 옵션 자리의 --quiet는 config의 옵션이 아니다. 모르는 전역 옵션도 거부한다.
blocked --quiet config
blocked --unknown-option value config

allowed
allowed config --quiet
allowed config --services
allowed config --images
allowed -f x config --quiet
allowed --profile p -f compose.price-load.yaml config --quiet
allowed ps
allowed -f compose.price-load.yaml up -d app
allowed -f compose.price-load-once.yaml run --rm price-load
allowed -f compose.price-load-once.yaml run --rm --no-deps price-load
allowed -f compose.price-load-once.yaml config --quiet
allowed up -d app
allowed logs app
allowed logs --tail 50 config
allowed exec app sh -c 'cat config'
allowed exec app sh -c "echo config"
allowed exec -T app config
allowed -f config ps
allowed --profile config up -d
allowed --version

echo "통과 ${passed}건"
exit "$failed"
