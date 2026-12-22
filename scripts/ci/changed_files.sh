#!/usr/bin/env bash
# CI에서 바뀐 파일 목록을 NUL 구분으로 stdout에 낸다. 얻지 못하면 아무것도 내지 않고 0으로 끝난다(판정은 안전 쪽).
# 인자: 비교 기준 SHA(PR은 base, push는 before) 와 head SHA
base="$1"; head="$2"
case "$base" in ""|0000000000000000000000000000000000000000) exit 0 ;; esac
git cat-file -e "$base^{commit}" 2>/dev/null || git fetch --no-tags --depth=1 origin "$base" 2>/dev/null || exit 0
git cat-file -e "$base^{commit}" 2>/dev/null || exit 0
git diff --name-only -z --no-renames "$base" "$head" 2>/dev/null || true
