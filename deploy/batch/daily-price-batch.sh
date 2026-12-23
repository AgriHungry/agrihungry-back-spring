#!/usr/bin/env bash
# SCRUM-54·80: 실측 소매가 일일 배치(운영 서버에서 실행). 수집(ML 이미지) -> 적재(BE 일회성 컨테이너) -> 실행 로그 -> 실패 메일.
# 서비스 app·mysql·redis 컨테이너를 다시 만들지 않는다. 가격 원값을 로그·메일에 남기지 않는다.
# 설치 위치: ~/agrihungry-batch/daily-price-batch.sh (0700). 설정: ~/agrihungry-batch/batch.conf (ML_IMAGE=...).
# 인자: --no-mail (실패해도 메일을 보내지 않는다. 수동 시험용)
set -Euo pipefail
umask 077
export TZ=Asia/Seoul
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

HOME_DIR="${HOME:?}"
BATCH="$HOME_DIR/agrihungry-batch"
DEPLOY="$HOME_DIR/agrihungry-be/deploy"
BASE=/srv/agrihungry-price-load
OUT="$BASE/daily"                 # 수집 산출물(uid 10001 소유). 컨테이너 안에서는 /out
REPORTS="$BASE/reports"           # BE 적재 기록
LOG="$BATCH/logs/daily-price.log" # 실행마다 한 줄(JSON)
KAMIS_ENV="$HOME_DIR/.config/agrihungry/kamis.env"        # KAMIS_CERT_KEY, KAMIS_CERT_ID (0600)
MAIL_KEY="$HOME_DIR/.config/agrihungry/resend-smtp-key"   # 0600
MAIL_TO=""     # batch.conf에서 지정한다(저장소에는 주소를 두지 않는다)
MAIL_FROM=""   # batch.conf에서 지정한다
APPROVAL=OWNER-APPROVED-DAILY-2026-12-06
CALC_RULE=REGION_MEDIAN_V1
MAX_DAYS=31                        # 한 번에 채우는 최대 일수(공백이 이보다 길면 실패로 알린다)
SEND_MAIL=1
for a in "$@"; do
  case "$a" in
    --no-mail) SEND_MAIL=0 ;;
    *) echo "unknown argument" >&2; exit 2 ;;
  esac
done

# shellcheck disable=SC1091
. "$BATCH/batch.conf"
: "${ML_IMAGE:?batch.conf에 ML_IMAGE를 지정한다}"

mkdir -p "$BATCH/logs"
started="$(date +%Y-%m-%dT%H:%M:%S%z)"
stage=init; start=""; end=""; collect_rc=""; load_rc=""; outcome=""; note=""; summary="{}"

log_line() { # $1=result
  RESULT="$1" STARTED="$started" STAGE="$stage" START="$start" END="$end" COLLECT_RC="$collect_rc" LOAD_RC="$load_rc" \
  OUTCOME="$outcome" NOTE="$note" SUMMARY="$summary" python3 - >>"$LOG" <<'PY'
import json, os, datetime
e = os.environ
try:
    s = json.loads(e["SUMMARY"] or "{}")
except Exception:
    s = {}
keep = ("status", "reason", "queries", "run_id", "market_rows", "market_observations", "market_quarantined", "collect_status")
print(json.dumps({
    "startedAt": e["STARTED"],
    "finishedAt": datetime.datetime.now().astimezone().strftime("%Y-%m-%dT%H:%M:%S%z"),
    "result": e["RESULT"], "stage": e["STAGE"], "start": e["START"], "end": e["END"],
    "collectExit": e["COLLECT_RC"], "loadExit": e["LOAD_RC"], "loadOutcome": e["OUTCOME"], "note": e["NOTE"],
    "collect": {k: s.get(k) for k in keep if k in s},
}, ensure_ascii=False))
PY
}

send_mail() { # 실패 알림. 본문에는 단계·코드·날짜만 넣는다.
  [ "$SEND_MAIL" = 1 ] || return 0
  STARTED="$started" STAGE="$stage" START="$start" END="$end" COLLECT_RC="$collect_rc" LOAD_RC="$load_rc" OUTCOME="$outcome" \
  NOTE="$note" KEYFILE="$MAIL_KEY" MAIL_TO="$MAIL_TO" MAIL_FROM="$MAIL_FROM" LOGFILE="$LOG" python3 - <<'PY' || echo "mail send failed" >&2
import os, smtplib, ssl
from email.message import EmailMessage
from pathlib import Path
e = os.environ
m = EmailMessage()
m["Subject"] = f"[agrimate] 가격 일일 배치 실패 ({e['STAGE']})"
m["From"] = e["MAIL_FROM"]
m["To"] = e["MAIL_TO"]
m.set_content("\n".join([
    "실측 소매가 일일 배치가 실패했습니다.",
    f"시작: {e['STARTED']}",
    f"단계: {e['STAGE']}",
    f"수집 구간: {e['START']} ~ {e['END']}",
    f"수집 종료 코드: {e['COLLECT_RC'] or '-'}",
    f"적재 종료 코드: {e['LOAD_RC'] or '-'} / 결과: {e['OUTCOME'] or '-'}",
    f"메모: {e['NOTE'] or '-'}",
    f"서버 로그: {e['LOGFILE']}",
    "다음 실행(매일)이 같은 구간을 다시 시도합니다. 같은 실패가 반복되면 확인이 필요합니다.",
]))
key = Path(e["KEYFILE"]).read_text().strip()
with smtplib.SMTP("smtp.resend.com", 587, timeout=30) as s:
    s.starttls(context=ssl.create_default_context())
    s.login("resend", key)
    s.send_message(m)
PY
}

fail() { note="${1:-$note}"; log_line FAILED; send_mail; echo "FAILED stage=$stage note=$note" >&2; exit 1; }
trap 'note="unexpected error at line $LINENO"; log_line FAILED; send_mail; exit 1' ERR

# 겹쳐 실행하지 않는다.
exec 9>"$BATCH/daily-price.lock"
flock -n 9 || { stage=lock; fail "another run holds the lock"; }

stage=precheck
[ "$(stat -c %a "$KAMIS_ENV")" = 600 ] || fail "kamis env file missing or not 0600"
docker image inspect "$ML_IMAGE" >/dev/null 2>&1 || fail "ML image not found"
[ "$(docker inspect -f '{{.State.Running}}' agrihungry-mysql-1 2>/dev/null)" = true ] || fail "mysql container not running"
[ -f "$DEPLOY/compose.price-load-once.yaml" ] || fail "compose.price-load-once.yaml missing"

stage=range
latest="$(docker exec agrihungry-mysql-1 sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot -N -B agrihungry -e "SELECT COALESCE(MAX(price_date), \"\") FROM price_daily_actual"')" || fail "cannot read latest price date"
[[ "$latest" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || fail "no existing price date (initial load is not this script's job)"
start="$(date -d "$latest + 1 day" +%F)"
# 수동 점검용: BATCH_START=YYYY-MM-DD 로 시작일을 앞당기면 이미 있는 날짜를 다시 받는다(값이 같으면 무변경, 다르면 입력 전체 거부).
if [ -n "${BATCH_START:-}" ]; then [[ "$BATCH_START" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || fail "bad BATCH_START"; start="$BATCH_START"; note="manual start override"; fi
end="$(date -d "yesterday" +%F)"
if [[ "$start" > "$end" ]]; then
  stage=done; note="already up to date (latest $latest)"; log_line UP_TO_DATE; echo "UP_TO_DATE"; exit 0
fi
days=$(( ( $(date -d "$end" +%s) - $(date -d "$start" +%s) ) / 86400 + 1 ))
[ "$days" -le "$MAX_DAYS" ] || fail "gap of $days days exceeds MAX_DAYS=$MAX_DAYS"

stage=collect
# ERR trap은 set +e와 무관하게 걸리므로 if로 종료 코드를 받는다.
if summary="$(docker run --rm --init --network bridge --memory 256m --env-file "$KAMIS_ENV" -v "$OUT:/out" "$ML_IMAGE" kamis-daily --start "$start" --end "$end" --out-root /out </dev/null 2>>"$BATCH/logs/collect-stderr.log")"; then collect_rc=0; else collect_rc=$?; fi
summary="$(printf '%s' "$summary" | tail -n 1)"
if [ "$collect_rc" = 10 ]; then
  stage=done; note="nothing to load"; log_line NOTHING_TO_LOAD; echo "NOTHING_TO_LOAD"; exit 0
fi
[ "$collect_rc" = 0 ] || fail "collector exit $collect_rc"

run_id="$(printf '%s' "$summary" | python3 -c 'import json,sys; print(json.load(sys.stdin)["run_id"])')" || fail "collector summary unreadable"
[[ "$run_id" =~ ^daily_[0-9]{8}_[0-9]{8}_[0-9TZ]+$ ]] || fail "unexpected run id"
snapshot="$OUT/frozen/$run_id"
sudo test -f "$snapshot/manifest.json" -a -f "$snapshot/market_rows.csv" || fail "snapshot files missing"

stage=backup
mkdir -p "$HOME_DIR/agrihungry-backups/daily-price"
dump="$HOME_DIR/agrihungry-backups/daily-price/before-$(date +%Y%m%dT%H%M%S).sql.gz"
backup_error=""
docker exec agrihungry-mysql-1 sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysqldump -uroot --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' | gzip >"$dump" || backup_error="db backup failed"
[ -n "$backup_error" ] || { gzip -t "$dump" && gunzip -c "$dump" | tail -n 1 | grep -q '^-- Dump completed'; } || backup_error="db backup not verified"
# 보존: 일일 백업 7개. 적재가 계속 실패해도 쌓이지 않게 덤프 직후에 정리한다. 깨진 덤프는 먼저 지워 정상 덤프를 밀어내지 않게 한다.
[ -z "$backup_error" ] || rm -f "$dump"
ls -t "$HOME_DIR"/agrihungry-backups/daily-price/before-*.sql.gz 2>/dev/null | tail -n +8 | xargs -r rm -f || true
[ -z "$backup_error" ] || fail "$backup_error"

stage=load
before="$(sudo sh -c "ls $REPORTS/*.result.json 2>/dev/null | wc -l")"
if ( cd "$DEPLOY" && PRICE_LOAD_SNAPSHOT_HOST_DIR="$snapshot" PRICE_LOAD_REPORT_HOST_DIR="$REPORTS" PRICE_LOAD_CALC_RULE_VERSION="$CALC_RULE" PRICE_LOAD_PRODUCTION_APPROVAL="$APPROVAL" bash dc.sh -f compose.price-load-once.yaml run --rm --no-deps -T price-load </dev/null ) >>"$BATCH/logs/load-output.log" 2>&1; then load_rc=0; else load_rc=$?; fi
after="$(sudo sh -c "ls $REPORTS/*.result.json 2>/dev/null | wc -l")"
if [ "$after" -gt "$before" ]; then
  outcome="$(sudo sh -c "ls -t $REPORTS/*.result.json | head -1 | xargs cat" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d.get("outcome",""), d.get("errorCode") or "")')"
else
  outcome="NO_RESULT_FILE"
fi
[ "$load_rc" = 0 ] || fail "load exit $load_rc"
[ "${outcome%% *}" = SUCCEEDED ] || fail "load result not SUCCEEDED"

stage=cleanup
# 보존: 수집 run 30일, 출력 로그 1MB 초과 시 끝 2000줄.
sudo find "$OUT/runs" "$OUT/processed" "$OUT/reports" "$OUT/frozen" -mindepth 1 -maxdepth 1 -type d -mtime +30 -exec rm -rf {} + 2>/dev/null || true
for f in "$BATCH/logs/collect-stderr.log" "$BATCH/logs/load-output.log"; do
  [ -f "$f" ] && [ "$(stat -c %s "$f")" -gt 1048576 ] && { tail -n 2000 "$f" >"$f.tmp" && mv "$f.tmp" "$f"; } || true
done

stage=done
log_line LOADED
echo "LOADED $start..$end"
