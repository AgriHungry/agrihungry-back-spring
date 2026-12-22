#!/usr/bin/env bash
# 제출용 docs/db/schema.sql 을 Flyway 마이그레이션에서 다시 만든다(SCRUM-56).
# 사용: bash scripts/docs/build-schema-sql.sh
# 같은 입력이면 바이트까지 같다(줄바꿈 LF, 시각·커밋 조회 없음). 형식을 바꾸면 SchemaSqlTest 도 함께 바꾼다.
set -euo pipefail
export LC_ALL=C

cd "$(dirname "$0")/../.."
migrations=src/main/resources/db/migration
header=scripts/docs/schema-sql-header.sql
out=docs/db/schema.sql

# 버전 번호 12자리의 V 파일만 있어야 이름 순서가 버전 순서이고, 단순 이어 붙이기가 성립한다.
for file in "$migrations"/*; do
    name=${file##*/}
    if [[ ! $name =~ ^V[0-9]{12}__[A-Za-z0-9_]+\.sql$ ]]; then
        echo "지원하지 않는 마이그레이션 파일: $name" >&2
        exit 1
    fi
    if grep -qF '${' "$file"; then
        echo "Flyway 자리표시자가 있어 이어 붙일 수 없다: $name" >&2
        exit 1
    fi
done

tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
{
    sed 's/\r$//' "$header"
    for file in "$migrations"/V*.sql; do
        printf '\n-- ===== %s =====\n' "${file##*/}"
        sed 's/\r$//' "$file"
    done
} >"$tmp"
cat "$tmp" >"$out"
echo "$out"
