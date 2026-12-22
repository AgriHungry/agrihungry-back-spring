#!/usr/bin/env bash
# SCRUM-79: app-rollback-check의 "이전" 소스 커밋을 실행마다 정한다. 읽기 전용 git만 쓴다(Docker·네트워크·자격 증명 없음).
#
# 규칙: 이전 = git merge-base(PR head, PR base)가 정확히 하나일 때 그 커밋. 고정 SHA·HEAD·다른 커밋으로 대신하지 않는다.
#   PR base가 브랜치 분기 뒤에 앞으로 나갔어도 새 base가 아니라 실제 공통 조상을 고른다.
#   마이그레이션이 같은 더 오래된 커밋을 찾아 내려가지 않는다(PR의 스키마 변경을 숨기지 않는다).
# 확인(하나라도 어긋나면 SHA를 내지 않고 0이 아닌 값으로 끝난다):
#   두 SHA가 40자리 소문자 hex이고 커밋으로 있음, 체크아웃한 HEAD = 현재, 공통 조상이 정확히 하나,
#   이전 ≠ 현재, 이전이 HEAD의 조상, 두 커밋의 마이그레이션 디렉터리 tree가 같음.
# 앱만 같은 스키마 사이에서 되돌리는 점검의 입력이다. DB 마이그레이션 롤백이나 운영 롤백 승인이 아니다.
#
# 사용:
#   source 한 뒤 resolve_previous_sha <현재 SHA> <PR base SHA> [마이그레이션 디렉터리]
#   또는 직접 실행: bash scripts/ci/rollback-source-check.sh <현재 SHA> <PR base SHA> [마이그레이션 디렉터리]
#   성공하면 표준 출력에 이전 SHA 한 줄만 낸다. 판단 근거·오류는 표준 오류로 낸다.
# source해도 셸 옵션을 바꾸지 않고 exit하지 않는다(실패는 return으로만 알린다). 호출하는 쪽의 set -e에 기대지 않는다.

ROLLBACK_SOURCE_DEFAULT_MIGRATION_DIR="src/main/resources/db/migration"

rollback_source_error() { printf '::error::%s\n' "$*" >&2; }
rollback_source_log() { printf '%s\n' "$*" >&2; }

# 인자로 받은 이름이 40자리 소문자 hex이고 그 커밋이 저장소에 있는지
rollback_source_commit_ok() { # 이름, SHA
  local got
  [[ $2 =~ ^[0-9a-f]{40}$ ]] || { rollback_source_error "$1 이(가) 40자리 소문자 hex 커밋 SHA가 아니다: '${2:0:80}'"; return 1; }
  got=$(git rev-parse --verify --quiet "$2^{commit}" 2>/dev/null) \
    || { rollback_source_error "$1 이(가) 저장소의 커밋이 아니다(없는 객체이거나 커밋이 아닌 객체): $2 (checkout fetch-depth: 0 필요)"; return 1; }
  [[ $got == "$2" ]] || { rollback_source_error "$1 이(가) 커밋을 가리키지 않는다: $2"; return 1; }
}

resolve_previous_sha() { # 현재 SHA, PR base SHA, [마이그레이션 디렉터리]
  local current=${1-} base=${2-} dir=${3:-$ROLLBACK_SOURCE_DEFAULT_MIGRATION_DIR}
  local head bases previous count previous_tree current_tree

  rollback_source_commit_ok "CURRENT_SHA(PR head)" "$current" || return 1
  rollback_source_commit_ok "PR_BASE_SHA(PR base)" "$base" || return 1

  head=$(git rev-parse --verify --quiet 'HEAD^{commit}' 2>/dev/null) \
    || { rollback_source_error "체크아웃한 HEAD를 읽지 못했다"; return 1; }
  [[ $head == "$current" ]] || { rollback_source_error "체크아웃한 커밋이 PR head와 다르다: HEAD=$head CURRENT_SHA=$current"; return 1; }

  # 공통 조상이 없으면 git merge-base가 1로 끝난다(관계없는 이력).
  bases=$(git merge-base --all "$current" "$base" 2>/dev/null) || bases=""
  count=$(printf '%s' "$bases" | grep -c . || true)
  ((count > 0)) || { rollback_source_error "PR head와 PR base의 공통 조상이 없다(관계없는 이력 또는 얕은 체크아웃)"; return 1; }
  ((count == 1)) || { rollback_source_error "PR head와 PR base의 공통 조상이 하나가 아니다(${count}개). 이전 버전을 하나로 정할 수 없다."; return 1; }
  previous=$bases
  [[ $previous =~ ^[0-9a-f]{40}$ ]] || { rollback_source_error "공통 조상 SHA 형식이 다르다"; return 1; }

  [[ $previous != "$current" ]] \
    || { rollback_source_error "공통 조상이 PR head 자신이다(head = base이거나 head가 base의 조상). 되돌릴 이전 버전이 없다."; return 1; }
  git merge-base --is-ancestor "$previous" HEAD 2>/dev/null \
    || { rollback_source_error "이전 커밋이 현재 커밋의 조상이 아니다: $previous"; return 1; }

  previous_tree=$(git rev-parse --verify --quiet "$previous:$dir" 2>/dev/null) \
    || { rollback_source_error "이전 커밋에 마이그레이션 디렉터리가 없다: $dir"; return 1; }
  current_tree=$(git rev-parse --verify --quiet "$current:$dir" 2>/dev/null) \
    || { rollback_source_error "현재 커밋에 마이그레이션 디렉터리가 없다: $dir"; return 1; }

  rollback_source_log "이전 소스 선택: PR base=$base PR head=$current merge-base=$previous"
  rollback_source_log "  마이그레이션 tree($dir): 이전=$previous_tree 현재=$current_tree"
  [[ $previous_tree == "$current_tree" ]] \
    || { rollback_source_error "Flyway 마이그레이션이 두 버전에서 다르다. 앱만 되돌리는 이 점검의 범위가 아니다. (이전=$previous 현재=$current)"; return 1; }

  printf '%s\n' "$previous"
}

if [[ ${BASH_SOURCE[0]} == "$0" ]]; then
  set -uo pipefail
  resolve_previous_sha "$@"
  exit
fi
