#!/usr/bin/env bash
# SCRUM-79: scripts/ci/rollback-source-check.sh(앱 롤백 점검의 이전 소스 선택) 오프라인 시험. Git Bash·Linux.
# mktemp 디렉터리 하나에 합성 git 저장소를 만들어 쓰고 끝나면 그 디렉터리만 지운다.
# Docker·네트워크·GitHub 자격 증명·이 저장소의 작업 트리를 쓰지 않는다. 사용자·시스템 git 설정(서명·훅·줄바꿈)도 읽지 않는다.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
helper=$(cd "$here/../../ci" && pwd)/rollback-source-check.sh
[[ -f $helper ]] || { echo "helper 없음: $helper" >&2; exit 2; }

# 작업 디렉터리: 명시한 임시 루트(TMPDIR 또는 /tmp)의 바로 아래, 고정 접두어의 mktemp 디렉터리 하나만 만들고 지운다.
# 루트·작업 경로는 cd -P·pwd -P로 절대 경로로 풀고, 만들 때와 지우기 직전에 같은 경계 확인을 한다. 다른 디렉터리·HOME은 건드리지 않는다.
WORK_PREFIX=agrihungry-s79-rollback
temp_root=$(cd -P -- "${TMPDIR:-/tmp}" && pwd -P) || { echo "임시 루트를 열 수 없다: ${TMPDIR:-/tmp}" >&2; exit 2; }
[[ $temp_root == /* && $temp_root != / ]] || { echo "임시 루트가 절대 경로가 아니거나 / 이다: $temp_root" >&2; exit 2; }
work_is_own() { # 경로. 임시 루트의 바로 아래, 접두어+6자 이름, 실제 디렉터리(심볼릭 링크 아님)일 때만 0
  local w=${1-}
  [[ -n $w && $w != "$temp_root" && ${w%/*} == "$temp_root" \
    && ${w##*/} =~ ^${WORK_PREFIX}\.[A-Za-z0-9]{6}$ && -d $w && ! -L $w ]]
}
work=$(mktemp -d "$temp_root/$WORK_PREFIX.XXXXXX") || { echo "mktemp 실패" >&2; exit 2; }
work=$(cd -P -- "$work" && pwd -P) || { echo "작업 디렉터리를 열 수 없다: $work" >&2; exit 2; }
work_is_own "$work" || { echo "작업 디렉터리가 임시 루트의 자기 디렉터리가 아니다(지우지 않음): $work" >&2; exit 2; }
cleanup_work() {
  if work_is_own "$work"; then
    rm -rf -- "$work"
  else
    echo "정리 거부: 자기 작업 디렉터리로 확인되지 않는다: ${work-}" >&2
  fi
}
trap cleanup_work EXIT

: > "$work/gitconfig"
export GIT_CONFIG_GLOBAL="$work/gitconfig" GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=fixture GIT_AUTHOR_EMAIL=fixture@example.invalid
export GIT_COMMITTER_NAME=fixture GIT_COMMITTER_EMAIL=fixture@example.invalid
export GIT_AUTHOR_DATE='2026-01-01T00:00:00Z' GIT_COMMITTER_DATE='2026-01-01T00:00:00Z'
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE GIT_OBJECT_DIRECTORY GIT_ALTERNATE_OBJECT_DIRECTORIES

MIG=src/main/resources/db/migration
repo="$work/repo"
failed=0
passed=0

g() { git -C "$repo" "$@"; }
put() { mkdir -p "$repo/$(dirname "$1")" && printf '%s\n' "$2" > "$repo/$1"; }
commit() { g add -A && g commit -q --allow-empty -m "$1" && g rev-parse HEAD; }
at() { g checkout -q --detach "$1"; }

# ---------------------------------------------------------------- fixture graph
#   c0 ── c1 ── c2(+V3 마이그레이션) ── c3
#    │     ├── ok1(앱만) ── sync(c3 병합)
#    │     ├── add(+V3b) / mod(V1 수정) / rm(V2 삭제)
#    ├── old1(앱만, c0에서 분기)
#    ├── x1 ─┬─ xm(x1+y1 병합)        criss-cross: merge-base(xm, ym) = {x1, y1}
#    └── y1 ─┴─ ym(y1+x1 병합)
#   orphan(관계없는 이력)
git init -q -b main "$repo"
put "$MIG/V1__init.sql" 'CREATE TABLE a (id INT);'
put "$MIG/V2__b.sql" 'CREATE TABLE b (id INT);'
put src/main/java/App.java 'class App {}'
c0=$(commit c0)
put src/main/java/App.java 'class App { int v = 1; }'
c1=$(commit c1)

g checkout -q -b feature-ok "$c1"
put src/main/java/App.java 'class App { int v = 2; }'
ok1=$(commit ok1)

at "$c1"; put "$MIG/V3b__pr.sql" 'CREATE TABLE pr (id INT);'; add=$(commit add)
at "$c1"; put "$MIG/V1__init.sql" 'CREATE TABLE a (id BIGINT);'; mod=$(commit mod)
at "$c1"; g rm -q "$MIG/V2__b.sql"; rm_=$(commit rm)

at "$c0"; put src/main/java/Old.java 'class Old {}'; old1=$(commit old1)

g checkout -q main
put "$MIG/V3__c.sql" 'CREATE TABLE c (id INT);'
c2=$(commit c2)
put src/main/java/Main.java 'class Main {}'
c3=$(commit c3)

# PR 브랜치가 앞으로 나간 base(c3)를 병합한 경우: 공통 조상은 c3, 마이그레이션도 c3와 같다.
at "$ok1"; g merge -q --no-edit --no-ff "$c3" >/dev/null; sync=$(g rev-parse HEAD)

at "$c0"; put src/main/java/X.java 'class X {}'; x1=$(commit x1)
at "$c0"; put src/main/java/Y.java 'class Y {}'; y1=$(commit y1)
at "$x1"; g merge -q --no-edit --no-ff "$y1" >/dev/null; xm=$(g rev-parse HEAD)
at "$y1"; g merge -q --no-edit --no-ff "$x1" >/dev/null; ym=$(g rev-parse HEAD)
[[ $(g merge-base --all "$xm" "$ym" | grep -c .) == 2 ]] || { echo "fixture: criss-cross 공통 조상이 2개가 아니다" >&2; exit 2; }

g checkout -q --orphan unrelated
g rm -rqf . >/dev/null
put "$MIG/V1__init.sql" 'CREATE TABLE a (id INT);'
put "$MIG/V2__b.sql" 'CREATE TABLE b (id INT);'
orphan=$(commit orphan)

blob=$(g rev-parse "$c1:$MIG/V1__init.sql")
tree=$(g rev-parse "$c1^{tree}")
missing=0123456789abcdef0123456789abcdef01234567
! g cat-file -e "$missing" 2>/dev/null || { echo "fixture: 없는 SHA가 존재한다" >&2; exit 2; }

# ---------------------------------------------------------------- assertions
run_helper() { # HEAD로 둘 커밋, 인자...
  local head=$1; shift
  at "$head"
  status=0
  (cd "$repo" && bash "$helper" "$@") > "$work/out" 2> "$work/err" || status=$?
}
report() { # 판정 0|1, 설명
  if [[ $1 == 0 ]]; then
    echo "PASS  $2"; passed=$((passed + 1))
  else
    echo "FAIL  $2 (exit $status, stdout='$(<"$work/out")')"; sed 's/^/      /' "$work/err"; failed=1
  fi
}
accept() { # 설명, 기대 SHA, HEAD, 현재, base
  local name=$1 want=$2; shift 2
  run_helper "$@"
  local ok=1
  [[ $status == 0 && $(<"$work/out") == "$want" ]] && ok=0
  report "$ok" "선택: $name"
}
reject() { # 설명, 오류에 있어야 할 문구, HEAD, 인자...
  local name=$1 want=$2; shift 2
  run_helper "$@"
  local ok=1
  [[ $status != 0 && ! -s $work/out ]] && grep -qF -- "$want" "$work/err" && ok=0
  report "$ok" "거부: $name"
}

FLYWAY='Flyway 마이그레이션이 두 버전에서 다르다'

accept "같은 스키마, base 그대로 → base(c1)" "$c1" "$ok1" "$ok1" "$c1"
accept "base가 분기 뒤 앞으로 나감(c3) → 실제 공통 조상 c1, 새 base 아님" "$c1" "$ok1" "$ok1" "$c3"
accept "c0에서 분기한 오래된 PR, base c3 → 공통 조상 c0" "$c0" "$old1" "$old1" "$c3"
accept "PR이 base(c3)를 병합해 따라잡음 → c3" "$c3" "$sync" "$sync" "$c3"
accept "마이그레이션 디렉터리 인자 생략과 명시가 같음" "$c1" "$ok1" "$ok1" "$c1" "$MIG"

reject "PR이 마이그레이션 추가" "$FLYWAY" "$add" "$add" "$c1"
reject "PR이 마이그레이션 수정" "$FLYWAY" "$mod" "$mod" "$c1"
reject "PR이 마이그레이션 삭제" "$FLYWAY" "$rm_" "$rm_" "$c1"
reject "PR 마이그레이션 추가, base가 앞으로 나가도 공통 조상과 비교" "$FLYWAY" "$add" "$add" "$c3"
# base가 분기 뒤 마이그레이션을 추가했어도 PR은 공통 조상과만 비교한다(PR head에 없는 base의 V3는 PR의 스키마 변경이 아니다).
accept "오래된 PR + 마이그레이션을 추가한 base(c2) → c0(마이그레이션 동일)" "$c0" "$old1" "$old1" "$c2"

reject "PR_BASE_SHA 빈 값" "PR_BASE_SHA" "$ok1" "$ok1" ""
reject "PR_BASE_SHA 인자 없음" "PR_BASE_SHA" "$ok1" "$ok1"
reject "CURRENT_SHA 빈 값" "CURRENT_SHA" "$ok1" "" "$c1"
reject "인자 모두 없음" "CURRENT_SHA" "$ok1"
reject "CURRENT_SHA 짧은 SHA" "CURRENT_SHA" "$ok1" "${ok1:0:12}" "$c1"
reject "PR_BASE_SHA 짧은 SHA" "PR_BASE_SHA" "$ok1" "$ok1" "${c1:0:7}"
reject "CURRENT_SHA 대문자 hex" "CURRENT_SHA" "$ok1" "${ok1^^}" "$c1"
reject "PR_BASE_SHA 이름(ref)" "PR_BASE_SHA" "$ok1" "$ok1" main
reject "PR_BASE_SHA에 개행 덧붙임" "PR_BASE_SHA" "$ok1" "$ok1" "$c1"$'\n'"$c3"
reject "PR_BASE_SHA 41자리" "PR_BASE_SHA" "$ok1" "$ok1" "${c1}0"
reject "없는 CURRENT_SHA 커밋" "CURRENT_SHA" "$ok1" "$missing" "$c1"
reject "없는 PR_BASE_SHA 커밋" "PR_BASE_SHA" "$ok1" "$ok1" "$missing"
reject "PR_BASE_SHA가 blob" "PR_BASE_SHA" "$ok1" "$ok1" "$blob"
reject "PR_BASE_SHA가 tree" "PR_BASE_SHA" "$ok1" "$ok1" "$tree"
reject "체크아웃한 HEAD ≠ CURRENT_SHA" "PR head와 다르다" "$add" "$ok1" "$c1"
reject "head = base" "공통 조상이 PR head 자신" "$c1" "$c1" "$c1"
reject "head가 base의 조상(c1 ⊂ c3)" "공통 조상이 PR head 자신" "$c1" "$c1" "$c3"
reject "관계없는 이력" "공통 조상이 없다" "$orphan" "$orphan" "$c1"
reject "공통 조상이 둘(criss-cross)" "하나가 아니다(2개)" "$xm" "$xm" "$ym"

# source 방식: 실패해도 호출 셸을 끝내지 않고(exit 없음), 셸 옵션을 바꾸지 않으며, SHA를 내지 않는다.
at "$ok1"
status=0
(
  cd "$repo"
  set -Eeuo pipefail
  before=$-
  # shellcheck source=scripts/ci/rollback-source-check.sh
  source "$helper"
  [[ $- == "$before" ]] || { echo "source가 셸 옵션을 바꿨다: $before → $-"; exit 1; }
  out=x
  out=$(resolve_previous_sha "$ok1" "$missing" 2>/dev/null) && { echo "없는 base를 받아들였다"; exit 1; }
  [[ -z $out ]] || { echo "실패했는데 SHA를 냈다: $out"; exit 1; }
  out=$(resolve_previous_sha "$add" "$c1" 2>/dev/null) && { echo "HEAD 불일치를 받아들였다"; exit 1; }
  [[ -z $out ]] || { echo "실패했는데 SHA를 냈다: $out"; exit 1; }
  out=$(resolve_previous_sha "$ok1" "$c3" 2>/dev/null) || { echo "정상 사례가 실패했다"; exit 1; }
  [[ $out == "$c1" ]] || { echo "선택이 다르다: $out"; exit 1; }
  echo alive
) > "$work/out" 2> "$work/err" || status=$?
ok=1; [[ $status == 0 && $(<"$work/out") == alive ]] && ok=0
report "$ok" "source 방식: set -e 셸에서 실패를 return으로만 알리고 옵션 불변, 정상 사례 선택"

# 감사 로그: 성공하면 base·head·merge-base·마이그레이션 tree를 표준 오류에 남긴다.
run_helper "$ok1" "$ok1" "$c3"
ok=1
grep -qF "PR base=$c3 PR head=$ok1 merge-base=$c1" "$work/err" \
  && grep -qF "이전=$(g rev-parse "$c1:$MIG") 현재=$(g rev-parse "$ok1:$MIG")" "$work/err" && ok=0
report "$ok" "감사 로그: base·head·merge-base·마이그레이션 tree"

echo "== $passed 통과, 실패 $failed"
exit "$failed"
