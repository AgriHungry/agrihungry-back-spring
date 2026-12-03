#!/usr/bin/env bash
# SCRUM-76: 운영 호스트에서 쓰는 compose 진입점. 항상 같은 두 파일과 prod.env를 쓴다.
# 예: bash dc.sh ps    bash dc.sh up -d    bash dc.sh logs --tail 50 app
# `config`는 --quiet 없이 쓰지 않는다(비밀이 출력된다).
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
if [[ ${1:-} == config && " $* " != *" --quiet "* && " $* " != *" --services "* && " $* " != *" --images "* ]]; then
  echo "dc.sh: 'config'는 비밀을 출력한다. 'config --quiet'만 허용한다." >&2
  exit 2
fi
exec docker compose --env-file prod.env -f compose.prod.yaml -f compose.https.yaml "$@"
