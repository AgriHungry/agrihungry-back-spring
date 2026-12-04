#!/usr/bin/env bash
# SCRUM-79: GitHub-hosted runner 전용 격리 복원 점검. 로컬·운영 호스트에서 실행하지 않는다.
# (.github/workflows/restore-check.yml이 단계별로 호출한다.)
#
# 하는 일: 합성 원본 스택(src)에서 앱의 Flyway로 스키마를 만들고 합성 예제 데이터를 넣은 뒤, 권한 제한 백업 계정으로 mysqldump 하고,
#   별도의 새 일회용 스택(dst: 새 볼륨·새 비밀)에 복원해 스키마·데이터·Flyway 이력이 같은지, dst가 src와 다른 서버·볼륨인지,
#   복원본으로 앱이 기동해 예제 데이터를 읽는지 확인한다. 정리는 이 실행의 두 compose 프로젝트에만 한정한다.
# 하지 않는 일: 실제 자격 증명·실데이터·운영 서버·R2·OAuth·KAMIS 사용, 덤프 업로드·보관, 덤프 내용·비밀 값 출력.
# 보여 주지 않는 것: 운영 백업·복구 준비(외부 보관, 암호화, 주기, RPO/RTO, 쓰기 중 백업, 실제 데이터 크기).
#
# PR #28의 deploy-stack-check.sh를 source해 스택 준비·준비 대기·정리 함수를 그대로 쓴다(그 파일은 바꾸지 않는다).
# SC2016: 작은따옴표 안의 $·백틱은 컨테이너 셸에서 확장하거나 SQL 문자 그대로 비교하려는 것이다.
# shellcheck disable=SC2016

[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted ]] \
  || { echo "::error::GitHub-hosted runner 전용이다. 다른 환경에서는 실행하지 않는다." >&2; exit 2; }

# shellcheck source=scripts/ci/deploy-stack-check.sh
source "$(dirname "${BASH_SOURCE[0]}")/deploy-stack-check.sh"   # set -Eeuo pipefail, umask 077 포함

PREFIX="agrihungry-restore-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT:-1}"
[[ $PREFIX =~ ^agrihungry-restore-[0-9]+-[0-9]+$ ]] || die "실행 접두어 형식 오류"
# shellcheck disable=SC2034  # source한 스크립트의 build_image·write_env·cleanup이 쓴다.
IMAGE="agrihungry-be:restore-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT:-1}"
WORK_DIR="$RUNNER_TEMP/$PREFIX-work"   # 덤프·지문. 700, 업로드하지 않고 cleanup에서 지운다.
SENTINEL_VOLUME="$PREFIX-sentinel"
SEED_SQL=scripts/ci/restore-check-seed.sql
DUMP="$WORK_DIR/backup.sql.gz"
MARKER_EMAIL=post-backup-marker@example.invalid
SEED_TITLE='복원 점검 게시글 🥬'
SEED_NICKNAME='복원회원'
SEED_GUEST_HASH=00275C0A0D1A2280FF000102030405060708090A0B0C0D0E0F10FDFEFF5C2700

# 이후의 dc()·prepare_stack·cleanup은 이 시점의 PROJECT·STACK_DIR에 작용한다.
use() {
  [[ $1 == src || $1 == dst ]] || die "대상 이름 오류: $1"
  PROJECT="$PREFIX-$1"
  STACK_DIR="$RUNNER_TEMP/$PROJECT"
}

# ---------------------------------------------------------------- MySQL helpers
# 비밀번호는 컨테이너 안에서만 파일·환경 변수로 읽는다(러너 명령행·로그에 나오지 않는다).
root_sql() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot --default-character-set=utf8mb4 -N -B --raw "$MYSQL_DATABASE" -e "$1"' sh "$1" </dev/null
}
app_sql() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -h127.0.0.1 -u"$MYSQL_USER" --default-character-set=utf8mb4 -N -B "$MYSQL_DATABASE" -e "$1"' sh "$1" </dev/null
}
backup_sql() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysql -ubackup -N -B agrihungry -e "$1"' sh "$1" </dev/null
}
list_tables() {
  root_sql "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME"
}
equals() { # 조회 함수, SQL, 기대값
  local got
  got=$("$1" "$2") || return 1
  [[ $got == "$3" ]] || { log "      기대와 다름: 기대=[$3] 실제=[$got]"; return 1; }
}
# 접속 실패 같은 다른 오류를 "거부"로 세지 않도록 MySQL 오류 번호까지 확인한다.
expect_mysql_error() { # 오류번호(정규식), 명령...
  local codes=$1 out rc=0; shift
  out=$("$@" 2>&1) || rc=$?
  ((rc != 0)) && [[ $out =~ ERROR[[:space:]]($codes)[[:space:]] ]]
}

# ---------------------------------------------------------------- fingerprints
# <접두 경로>.schema: DB 기본값 + 모든 테이블의 SHOW CREATE TABLE + 뷰·트리거·루틴·이벤트 개수
# <접두 경로>.data:   테이블별 행 수와, 기본키 순 root 덤프의 sha256(행 내용은 파일에도 남기지 않는다). 생성 컬럼 값은 덤프에 없어 따로 확인한다.
# <접두 경로>.flyway: flyway_schema_history 전체 열
fingerprint() {
  local out=$1 listing t rows sum
  local -a tables=()
  listing=$(list_tables) || return 1
  mapfile -t tables <<<"$listing"
  [[ -n ${tables[0]:-} ]] || { log "      테이블이 없다"; return 1; }
  root_sql "SELECT DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = DATABASE()" > "$out.schema" || return 1
  root_sql "SELECT (SELECT COUNT(*) FROM information_schema.VIEWS WHERE TABLE_SCHEMA = DATABASE()),
                   (SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = DATABASE()),
                   (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = DATABASE()),
                   (SELECT COUNT(*) FROM information_schema.EVENTS WHERE EVENT_SCHEMA = DATABASE())" >> "$out.schema" || return 1
  : > "$out.data"
  for t in "${tables[@]}"; do
    [[ $t =~ ^[a-z_]+$ ]] || { log "      예상하지 못한 테이블 이름"; return 1; }
    root_sql "SHOW CREATE TABLE \`$t\`" >> "$out.schema" || return 1
    rows=$(root_sql "SELECT COUNT(*) FROM \`$t\`") || return 1
    sum=$(dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysqldump -uroot --single-transaction --no-tablespaces --default-character-set=utf8mb4 --no-create-info --compact --skip-extended-insert --order-by-primary --hex-blob "$MYSQL_DATABASE" "$1"' sh "$t" </dev/null | sha256sum) || return 1
    printf '%s rows=%s sha256=%s\n' "$t" "$rows" "${sum%% *}" >> "$out.data"
  done
  root_sql "SELECT installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success FROM flyway_schema_history ORDER BY installed_rank" > "$out.flyway"
}
# 스키마(저장소에 공개된 DDL), 행 수·해시, Flyway 이력만 비교하므로 차이를 출력해도 행 내용·비밀은 나오지 않는다.
same_file() {
  [[ -s $1 && -s $2 ]] || { log "      비교할 지문이 비어 있다"; return 1; }
  diff "$1" "$2"
}

mysql_container() { dc ps --all -q mysql; }
mysql_volume() {
  docker inspect -f '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}}{{end}}{{end}}' "$(mysql_container)"
}
record_identity() { # <접두 경로>
  root_sql "SELECT @@server_uuid" > "$1.uuid" || return 1
  mysql_container > "$1.container" || return 1
  mysql_volume > "$1.volume" || return 1
  [[ -s $1.uuid && -s $1.container && -s $1.volume ]]
}

finish_checks() {
  ((UNKNOWNS == 0)) || log "확인하지 못한 항목 ${UNKNOWNS}개(UNKNOWN 줄): 통과로 세지 않는다."
  ((FAILED == 0)) || die "$1 단계에 실패 항목이 있다(위 FAIL 줄)"
}

# ---------------------------------------------------------------- source
check_every_table_seeded() { # 새 마이그레이션이 테이블을 추가하고 시드를 갱신하지 않으면 UNKNOWN(그 테이블의 데이터 복원은 확인되지 않음)
  local listing t rows empty=""
  local -a tables=()
  listing=$(list_tables) || return 1
  mapfile -t tables <<<"$listing"
  for t in "${tables[@]}"; do
    rows=$(root_sql "SELECT COUNT(*) FROM \`$t\`") || return 1
    [[ $rows != 0 ]] || empty+=" $t"
  done
  [[ -z $empty ]] || { log "      예제 데이터가 없는 테이블:$empty"; return 2; }
}

source_stage() {
  require_tools
  install -d -m 700 "$WORK_DIR"
  use src
  prepare_stack
  start_stack
  check_flyway_applied || die "원본의 Flyway 적용 상태가 저장소와 다르다"
  dc stop app   # 이후 원본에 앱의 쓰기가 없게 한다(쓰기 중 백업의 일관성은 이 점검 범위가 아니다).
  dc exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -h127.0.0.1 -u"$MYSQL_USER" --default-character-set=utf8mb4 "$MYSQL_DATABASE"' < "$SEED_SQL"
  run_check "원본의 모든 테이블에 합성 예제 데이터가 있음" check_every_table_seeded
  finish_checks source
}

# ---------------------------------------------------------------- backup
# 가이드 6절의 계정·권한과 같다. 가이드의 `sed "s/@PW@/…/"`는 컨테이너 프로세스 인자에 비밀번호가 잠깐 보이므로,
# 여기서는 셸 heredoc으로 mysql 표준 입력에만 넣는다.
create_backup_account() {
  dc exec -T mysql sh -s <<'REMOTE'
set -eu
pw=$(cat /run/secrets/mysql_backup_password)
MYSQL_PWD=$(cat /run/secrets/mysql_root_password)
export MYSQL_PWD
mysql -uroot <<SQL
CREATE USER 'backup'@'localhost' IDENTIFIED BY '$pw';
GRANT SELECT, SHOW VIEW, TRIGGER ON agrihungry.* TO 'backup'@'localhost';
SQL
REMOTE
}
check_backup_grants_exact() {
  local got want
  got=$(backup_sql "SHOW GRANTS" | LC_ALL=C sort) || return 1
  want=$(printf '%s\n' \
    'GRANT SELECT, SHOW VIEW, TRIGGER ON `agrihungry`.* TO `backup`@`localhost`' \
    'GRANT USAGE ON *.* TO `backup`@`localhost`' | LC_ALL=C sort)
  [[ $got == "$want" ]] || { log "      실제 권한:"; log "$got"; return 1; }
}
backup_tcp() {
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysql -h mysql --protocol=TCP -ubackup -e "SELECT 1"' </dev/null
}
check_backup_network_rejected() {
  # 대조군: 같은 주소·TCP로 앱 계정은 접속된다(거부가 접속 불가 때문이 아님).
  dc exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -h mysql --protocol=TCP -u"$MYSQL_USER" -e "SELECT 1"' </dev/null >/dev/null \
    && expect_mysql_error '1045|1130' backup_tcp
}

take_dump() { # 가이드 6절의 백업 명령. pipefail(상위 set -o pipefail)이 있어야 mysqldump 실패가 gzip 성공에 가려지지 않는다.
  dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysqldump -ubackup --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' </dev/null \
    | gzip > "$DUMP"
}
check_dump_complete() {
  local last
  gzip -t "$DUMP" || return 1
  last=$(gunzip -c "$DUMP" | tail -n 1) || return 1
  [[ $last == "-- Dump completed"* && $(stat -c %a "$DUMP") == 600 ]]
}
# 계정·권한·DB 선택 문장이 없어야 복원 대상이 명령행에서 지정한 DB로 고정된다.
check_dump_scope() {
  local hits
  hits=$(grep -Ec '^(CREATE USER|ALTER USER|GRANT |CREATE DATABASE|DROP DATABASE|USE )' <(gunzip -c "$DUMP") || true)
  [[ $hits == 0 ]]
}
check_dump_has_all_tables() {
  local listing t found
  local -a tables=()
  listing=$(list_tables) || return 1
  mapfile -t tables <<<"$listing"
  for t in "${tables[@]}"; do
    found=$(grep -Fc "CREATE TABLE \`$t\` (" <(gunzip -c "$DUMP") || true)
    [[ $found == 1 ]] || { log "      덤프에 없는 테이블: $t"; return 1; }
  done
}

backup_stage() {
  use src
  create_backup_account
  run_check "백업 계정 권한이 agrihungry의 SELECT·SHOW VIEW·TRIGGER뿐" check_backup_grants_exact
  run_check "백업 계정: INSERT 거부" expect_mysql_error '1142' backup_sql "INSERT INTO price_region (source_region_code, name, active, created_at, updated_at) VALUES ('x', 'x', 0, NOW(6), NOW(6))"
  run_check "백업 계정: UPDATE 거부" expect_mysql_error '1142' backup_sql "UPDATE member SET bio = bio"
  run_check "백업 계정: DELETE 거부" expect_mysql_error '1142' backup_sql "DELETE FROM post_like"
  run_check "백업 계정: DDL(DROP TABLE) 거부" expect_mysql_error '1142' backup_sql "DROP TABLE post_like"
  run_check "백업 계정: mysql.user 조회 거부" expect_mysql_error '1142|1044' backup_sql "SELECT user FROM mysql.user"
  run_check "백업 계정: 계정 생성 거부" expect_mysql_error '1227' backup_sql "CREATE USER 'x'@'localhost'"
  run_check "백업 계정: 네트워크(TCP) 접속 거부" check_backup_network_rejected
  finish_checks "백업 계정"

  record_identity "$WORK_DIR/src" || die "원본 식별 정보를 기록하지 못했다"
  fingerprint "$WORK_DIR/src" || die "원본 지문을 만들지 못했다"
  take_dump || die "백업 계정 mysqldump 실패"
  run_check "덤프가 끝까지 기록됨(gzip 무결성, 완료 표시, 0600)" check_dump_complete
  run_check "덤프에 계정·권한·DB 전환 문장이 없음" check_dump_scope
  run_check "덤프에 원본의 모든 테이블 정의가 있음" check_dump_has_all_tables
  # 백업 뒤에 원본에만 생기는 행. 복원 대상에 보이면 원본을 보고 있거나 백업이 아닌 경로로 데이터가 들어간 것이다.
  app_sql "INSERT INTO member (id, email, nickname, role, status, created_at, updated_at) VALUES (199, '$MARKER_EMAIL', '백업이후', 'USER', 'ACTIVE', NOW(6), NOW(6))"
  run_check "백업 이후 표식 행이 원본에 있음" equals root_sql "SELECT COUNT(*) FROM member WHERE email = '$MARKER_EMAIL'" 1
  finish_checks backup
}

# ---------------------------------------------------------------- restore
# 복원 전 관문. 하나라도 어긋나면 덤프를 넣지 않는다.
guard_restore_target() {
  local side=$WORK_DIR/dst tables keys
  record_identity "$side" || die "복원 대상 식별 정보를 읽지 못했다"
  [[ $(<"$side.uuid") != "$(<"$WORK_DIR/src.uuid")" ]] || die "복원 대상 server_uuid가 원본과 같다"
  [[ $(<"$side.container") != "$(<"$WORK_DIR/src.container")" ]] || die "복원 대상 컨테이너가 원본과 같다"
  [[ $(<"$side.volume") != "$(<"$WORK_DIR/src.volume")" ]] || die "복원 대상 볼륨이 원본과 같다"
  [[ $(<"$side.volume") == "${PROJECT}_mysql-data" ]] || die "복원 대상 볼륨이 이 실행의 dst 프로젝트 것이 아니다"
  tables=$(root_sql "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()") || die "복원 대상을 조회하지 못했다"
  [[ $tables == 0 ]] || die "복원 대상 DB가 비어 있지 않다"
  keys=$(dc exec -T redis redis-cli dbsize </dev/null) || die "복원 대상 Redis를 조회하지 못했다"
  [[ $keys == 0 ]] || die "복원 대상 Redis가 비어 있지 않다"
  log "복원 대상 확인: 원본과 다른 server_uuid·컨테이너·볼륨, DB 테이블 0개, Redis 키 0개"
}

restore_stage() {
  local running
  [[ -s $DUMP ]] || die "덤프가 없다"
  use src
  dc stop --timeout 30   # 이후 단계는 원본이 멈춘 상태에서 진행한다(복원본 앱이 원본에 의존할 수 없고, 8080도 비운다).
  running=$(dc ps --status running -q)
  [[ -z $running ]] || die "원본 컨테이너가 아직 실행 중이다"

  use dst
  prepare_stack   # 새 비밀, 새 프로젝트(새 볼륨). 원본의 비밀·계정을 쓰지 않는다.
  # 복원본에서는 게시글·프로필 이미지 정리 작업자를 끈다(SCRUM-79 운영·복구 검토 §6). 저장소는 예시 파일 기본값 none이다.
  printf 'POST_IMAGE_MAINTENANCE_ENABLED=false\nPROFILE_IMAGE_CLEANUP_ENABLED=false\n' >> "$STACK_DIR/prod.env"
  dc up --detach --wait --wait-timeout 420 --pull never mysql redis
  guard_restore_target
  gunzip -c "$DUMP" | dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot agrihungry'
  log "덤프를 복원 대상에 적재함"
}

# ---------------------------------------------------------------- verify
check_api_has_string() { # 경로, 기대 문자열
  local body
  body=$(curl -fsS --max-time 10 "http://127.0.0.1:8080$1") || return 1
  jq -e --arg v "$2" 'any(.. | strings; . == $v)' <<<"$body" >/dev/null
}
check_maintenance_disabled() {
  [[ $(dc exec -T app printenv POST_IMAGE_MAINTENANCE_ENABLED </dev/null) == false \
    && $(dc exec -T app printenv PROFILE_IMAGE_CLEANUP_ENABLED </dev/null) == false \
    && $(dc exec -T app printenv POST_IMAGE_STORAGE </dev/null) == none ]]
}
check_unchanged_after_boot() {
  fingerprint "$WORK_DIR/dst-booted" || return 1
  same_file "$WORK_DIR/src.schema" "$WORK_DIR/dst-booted.schema" \
    && same_file "$WORK_DIR/src.data" "$WORK_DIR/dst-booted.data" \
    && same_file "$WORK_DIR/src.flyway" "$WORK_DIR/dst-booted.flyway"
}

verify_stage() {
  use dst
  fingerprint "$WORK_DIR/dst" || die "복원 대상 지문을 만들지 못했다"
  run_check "스키마가 원본과 같음(DB 기본값, SHOW CREATE TABLE, 뷰·트리거·루틴·이벤트 수)" same_file "$WORK_DIR/src.schema" "$WORK_DIR/dst.schema"
  run_check "테이블별 행 수·내용 해시가 백업 시점의 원본과 같음" same_file "$WORK_DIR/src.data" "$WORK_DIR/dst.data"
  run_check "Flyway 이력 전체 열이 원본과 같음" same_file "$WORK_DIR/src.flyway" "$WORK_DIR/dst.flyway"
  run_check "Flyway 성공 버전이 저장소 마이그레이션과 정확히 일치" check_flyway_applied
  run_check "백업 이후 표식 행이 복원 대상에 없음" equals root_sql "SELECT COUNT(*) FROM member WHERE email = '$MARKER_EMAIL'" 0
  run_check "예제 데이터: 한글·이모지 게시글 제목" equals root_sql "SELECT title FROM post WHERE id = 201" "$SEED_TITLE"
  run_check "예제 데이터: 따옴표·역슬래시·줄바꿈 본문" equals root_sql "SELECT content = CONCAT('It', CHAR(39 USING utf8mb4), 's \"quoted\" ', CHAR(92 USING utf8mb4), ' backslash', CHAR(10 USING utf8mb4), '둘째 줄') FROM post WHERE id = 201" 1
  run_check "예제 데이터: 이진 값(VARBINARY 32바이트)" equals root_sql "SELECT HEX(guest_hash) FROM post_daily_view WHERE id = 802" "$SEED_GUEST_HASH"
  run_check "예제 데이터: DECIMAL(14,4) 가격" equals root_sql "SELECT price FROM price_daily_actual WHERE id = 41" 1234.5678
  run_check "생성 컬럼: 활성 회원만 active_email이 채워짐" equals root_sql "SELECT GROUP_CONCAT(CONCAT(id, ':', active_email IS NOT NULL) ORDER BY id) FROM member" "101:1,102:1,103:0"

  # 복원본으로 앱 기동: ddl-auto=validate 통과, Flyway가 새로 적용하는 것 없음.
  local booted=0
  if dc up --detach --wait --wait-timeout 420 --pull never && wait_app_ready; then
    booted=1
    pass "복원본으로 앱 기동: /actuator/health = UP"
  else
    fail "복원본으로 앱 기동: /actuator/health = UP"
  fi
  if ((booted)); then
    run_check "복원본 앱의 이미지 정리 작업자 꺼짐·저장소 none" check_maintenance_disabled
    run_check "복원본 앱 API가 예제 게시글을 반환" check_api_has_string /api/v1/posts "$SEED_TITLE"
    run_check "복원본 앱 API가 예제 회원 프로필을 반환" check_api_has_string /api/v1/members/101 "$SEED_NICKNAME"
    run_check "앱 기동·조회 뒤에도 스키마·데이터·Flyway 이력이 원본 백업 시점과 같음" check_unchanged_after_boot
  else
    skip "복원본 앱 API·기동 후 지문"
  fi

  # 제약이 복원본에서도 실제로 동작하는지(일회용 대상에만 시도한다. 지문 비교가 끝난 뒤).
  run_check "복원본: 활성 이메일 중복 거부(UNIQUE 생성 컬럼)" expect_mysql_error '1062' app_sql "INSERT INTO member (email, nickname, role, status, created_at, updated_at) SELECT email, '중복시험', 'USER', 'ACTIVE', NOW(6), NOW(6) FROM member WHERE id = 101"
  run_check "복원본: 자기 팔로우 거부(CHECK)" expect_mysql_error '3819' app_sql "INSERT INTO follow (follower_id, following_id, created_at, updated_at) VALUES (101, 101, NOW(6), NOW(6))"
  run_check "복원본: 없는 게시글의 댓글 거부(FK)" expect_mysql_error '1452' app_sql "INSERT INTO comment (post_id, member_id, content, created_at, updated_at) VALUES (999999, 101, 'x', NOW(6), NOW(6))"
  finish_checks verify
  log "실패 항목 없음(UNKNOWN ${UNKNOWNS}개)"
}

# ---------------------------------------------------------------- diagnose / cleanup
diagnose_both() {
  local side
  for side in src dst; do
    use "$side"
    log "=== $PROJECT"
    diagnose
  done
}

leftovers() { # 현재 PROJECT 라벨의 컨테이너·볼륨·네트워크 수
  local lbl="label=com.docker.compose.project=$PROJECT" c v n
  c=$(docker ps -aq --filter "$lbl") || return 1
  v=$(docker volume ls -q --filter "$lbl") || return 1
  n=$(docker network ls -q --filter "$lbl") || return 1
  printf '%s\n%s\n%s\n' "$c" "$v" "$n" | grep -c . || true
}

cleanup_both() {
  local side left bad=0
  # 대조군: 이 실행의 compose 프로젝트에 속하지 않는 볼륨은 정리 뒤에도 남아야 한다.
  docker volume create "$SENTINEL_VOLUME" >/dev/null || bad=1
  for side in dst src; do
    use "$side"
    [[ $PROJECT =~ ^agrihungry-restore-[0-9]+-[0-9]+-(src|dst)$ ]] || die "정리 대상 이름 형식 오류"
    cleanup   # deploy-stack-check.sh: 이 PROJECT의 compose 자원, 이미지 태그, STACK_DIR만 지운다.
    set -e    # cleanup이 set +e를 남긴다.
    left=$(leftovers) || left=unknown
    [[ $left == 0 ]] || { log "::error::$PROJECT 자원이 남았거나 확인하지 못했다: $left"; bad=1; }
  done
  if docker volume inspect "$SENTINEL_VOLUME" >/dev/null 2>&1; then
    docker volume rm "$SENTINEL_VOLUME" >/dev/null || bad=1
    log "정리 범위 확인: 프로젝트 밖 대조 볼륨은 정리에 영향받지 않았고, 확인 후 삭제함"
  else
    log "::error::프로젝트 밖 대조 볼륨이 사라졌거나 만들지 못했다"
    bad=1
  fi
  rm -rf "$WORK_DIR"
  [[ ! -e $WORK_DIR ]] || { log "::error::덤프 작업 디렉터리가 남았다"; bad=1; }
  ((bad == 0)) || die "정리 확인 실패"
  log "정리 완료: src·dst 프로젝트 자원 0개, 덤프 삭제"
}

restore_usage() { log "사용법: $0 {build|source|backup|restore|verify|diagnose|cleanup}"; }

restore_main() {
  case "${1:-}" in
    build) require_tools; build_image ;;
    source) source_stage ;;
    backup) backup_stage ;;
    restore) restore_stage ;;
    verify) verify_stage ;;
    diagnose) diagnose_both ;;
    cleanup) cleanup_both ;;
    *) restore_usage; exit 2 ;;
  esac
}

restore_main "$@"
