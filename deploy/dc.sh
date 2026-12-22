#!/usr/bin/env bash
# SCRUM-76: 운영 호스트에서 쓰는 compose 진입점. 항상 같은 두 파일과 prod.env를 쓴다.
# 예: bash dc.sh ps    bash dc.sh up -d    bash dc.sh logs --tail 50 app
# `config`는 --quiet 없이 쓰지 않는다(비밀이 출력된다). 앞에 전역 옵션(`-f <파일>` 등)이 와도 같다.
# 시험(docker 불필요): scripts/verify/scrum72-price-load/dc_guard_test.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

# 전역 옵션과 그 값을 건너뛰어 하위 명령을 찾는다. 모르는 전역 옵션은 값을 받는지 알 수 없어 하위 명령을 잘못 짚을 수 있으므로 거부한다.
subcommand=""
rest=()
skip_value=""
for arg in "$@"; do
  if [[ -n $subcommand ]]; then rest+=("$arg"); continue; fi
  if [[ -n $skip_value ]]; then skip_value=""; continue; fi
  case $arg in
    -f | --file | -p | --project-name | --profile | --env-file | --project-directory | --ansi | --progress | --parallel) skip_value=1 ;;
    --file=* | --project-name=* | --profile=* | --env-file=* | --project-directory=* | --ansi=* | --progress=* | --parallel=*) ;;
    -f?* | -p?*) ;;
    --all-resources | --compatibility | --dry-run | --verbose | --help | -h | --version | -v) ;;
    -*)
      echo "dc.sh: 모르는 전역 옵션 '$arg'. 'config' 검사를 할 수 없어 실행하지 않는다." >&2
      exit 2
      ;;
    *) subcommand=$arg ;;
  esac
done
# `convert`는 `config`의 별칭이다.
if [[ $subcommand == config || $subcommand == convert ]]; then
  args=" ${rest[*]-} "
  if [[ $args != *" --quiet "* && $args != *" --services "* && $args != *" --images "* ]]; then
    echo "dc.sh: 'config'는 비밀을 출력한다. 'config --quiet'만 허용한다." >&2
    exit 2
  fi
fi
exec docker compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml "$@"
