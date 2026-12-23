#!/usr/bin/env bash
# AgriHungry 운영 참고용 가격 예측 일일 배치 (SCRUM-122, 사용자 2026-12-11 승인)
# 소매 이력 내보내기(운영 DB 읽기) -> ML service-forecast -> BE 예측 적재(compose.price-forecast-load-once.yaml).
# 실측 배치(daily-price-batch.sh) 다음에 cron이 이어서 실행한다. 실측 배치가 실패했어도 실행한다(있는 이력까지만 쓴다).
# 가격 값은 로그·메일에 남기지 않는다. 같은 날 다시 실행하면 처음 만든 산출물을 다시 적재한다(BE는 무변경 성공).
#   daily-forecast-batch.sh [--no-mail] [--no-load]
#   FORECAST_OUT_NAME=<이름>  산출물 폴더 이름(기본 yyyymmdd). 점검용이며 --no-load와 함께만 쓴다.
set -Eeuo pipefail
umask 077
export TZ=Asia/Seoul
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin

HOME_DIR="${HOME:?}"
BATCH="$HOME_DIR/agrihungry-batch"
DEPLOY="$HOME_DIR/agrihungry-be/deploy"
F=/srv/agrihungry-price-load/forecast      # uid 10001 소유. 컨테이너 안에서는 /data
REPORTS=/srv/agrihungry-price-load/reports # BE 적재 기록
LOG="$BATCH/logs/daily-forecast.log"       # 실행마다 한 줄(JSON)
MAIL_KEY="$HOME_DIR/.config/agrihungry/resend-smtp-key"
MAIL_TO=""     # batch.conf에서 지정한다(저장소에는 주소를 두지 않는다)
MAIL_FROM=""   # batch.conf에서 지정한다
APPROVAL=OWNER-APPROVED-FORECAST-2026-12-11
FORECAST_MODEL=lgbm-price-v1               # batch.conf에서 바꿀 수 있다
PRODUCT_CODES='"245","411","418","232","258","225","151","246","213","242","214","316"'
SEND_MAIL=1; DO_LOAD=1
for a in "$@"; do
  case "$a" in
    --no-mail) SEND_MAIL=0 ;;
    --no-load) DO_LOAD=0 ;;
    *) echo "unknown argument" >&2; exit 2 ;;
  esac
done

# shellcheck disable=SC1091
. "$BATCH/batch.conf"
: "${ML_IMAGE:?batch.conf에 ML_IMAGE를 지정한다}"

mkdir -p "$BATCH/logs"
started="$(date +%Y-%m-%dT%H:%M:%S%z)"
base_date="$(date +%F)"; ymd="$(date +%Y%m%d)"
out_name="${FORECAST_OUT_NAME:-$ymd}"
stage=init; forecast_rc=""; load_rc=""; outcome=""; note=""; summary="{}"; rows=""

log_line() { # $1=result
  RESULT="$1" STARTED="$started" STAGE="$stage" BASE_DATE="$base_date" MODEL="$FORECAST_MODEL" FORECAST_RC="$forecast_rc" LOAD_RC="$load_rc" \
  OUTCOME="$outcome" NOTE="$note" SUMMARY="$summary" ROWS="$rows" python3 - >>"$LOG" <<'PY'
import json, os, datetime
e = os.environ
try:
    s = json.loads(e["SUMMARY"] or "{}")
except Exception:
    s = {}
keep = ("status", "reason", "batch_key", "series_total", "series_with_predictions", "series_missing",
        "prediction_points", "elapsed_seconds", "peak_memory_mb", "wholesale_status")
print(json.dumps({
    "startedAt": e["STARTED"],
    "finishedAt": datetime.datetime.now().astimezone().strftime("%Y-%m-%dT%H:%M:%S%z"),
    "result": e["RESULT"], "stage": e["STAGE"], "baseDate": e["BASE_DATE"], "model": e["MODEL"],
    "historyRows": e["ROWS"], "forecastExit": e["FORECAST_RC"], "loadExit": e["LOAD_RC"],
    "loadOutcome": e["OUTCOME"], "note": e["NOTE"],
    "forecast": {k: s.get(k) for k in keep if k in s},
}, ensure_ascii=False))
PY
}

send_mail() { # 실패 알림. 본문에는 단계·코드·날짜만 넣는다.
  [ "$SEND_MAIL" = 1 ] || return 0
  STARTED="$started" STAGE="$stage" BASE_DATE="$base_date" FORECAST_RC="$forecast_rc" LOAD_RC="$load_rc" OUTCOME="$outcome" \
  NOTE="$note" KEYFILE="$MAIL_KEY" MAIL_TO="$MAIL_TO" MAIL_FROM="$MAIL_FROM" LOGFILE="$LOG" python3 - <<'PY' || echo "mail send failed" >&2
import os, smtplib, ssl
from email.message import EmailMessage
from pathlib import Path
e = os.environ
m = EmailMessage()
m["Subject"] = f"[agrimate] 가격 예측 일일 배치 실패 ({e['STAGE']})"
m["From"] = e["MAIL_FROM"]
m["To"] = e["MAIL_TO"]
m.set_content("\n".join([
    "참고용 가격 예측 일일 배치가 실패했습니다.",
    f"시작: {e['STARTED']}",
    f"단계: {e['STAGE']}",
    f"기준일: {e['BASE_DATE']}",
    f"예측 종료 코드: {e['FORECAST_RC'] or '-'}",
    f"적재 종료 코드: {e['LOAD_RC'] or '-'} / 결과: {e['OUTCOME'] or '-'}",
    f"메모: {e['NOTE'] or '-'}",
    f"서버 로그: {e['LOGFILE']}",
    "화면에는 7일 이내의 마지막 예측이 계속 보입니다. 다음 실행(매일)이 새 기준일로 다시 만듭니다.",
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

# 실측 배치와 같은 잠금을 쓴다(겹쳐 실행하지 않는다). 앞선 실행이 끝나기를 30분까지 기다린다.
exec 9>"$BATCH/daily-price.lock"
flock -w 1800 9 || { stage=lock; fail "another run holds the lock"; }

stage=precheck
[ "$DO_LOAD" = 1 ] || [ -n "${FORECAST_OUT_NAME:-}" ] || fail "--no-load needs FORECAST_OUT_NAME"
[ "$DO_LOAD" = 0 ] || [ -z "${FORECAST_OUT_NAME:-}" ] || fail "FORECAST_OUT_NAME is only for --no-load"
[[ "$out_name" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,40}$ ]] || fail "bad out name"
[[ "$FORECAST_MODEL" =~ ^[a-z0-9][a-z0-9.-]{0,40}$ ]] || fail "bad model name"
docker image inspect "$ML_IMAGE" >/dev/null 2>&1 || fail "ML image not found"
[ "$(docker inspect -f '{{.State.Running}}' agrihungry-mysql-1 2>/dev/null)" = true ] || fail "mysql container not running"
[ -f "$DEPLOY/compose.price-forecast-load-once.yaml" ] || fail "compose.price-forecast-load-once.yaml missing"
sudo test -d "$F/in" -a -d "$F/out" || fail "forecast folders missing"

out_dir="$F/out/$out_name"
if sudo test -f "$out_dir/forecast-batch.json" -a -f "$out_dir/forecast_artifact.json"; then
  note="reusing today's artifact"
else
  # 머리 없이 남은 폴더는 끝나지 않은 실행의 흔적이다(본문을 먼저, 머리를 나중에 쓴다). 지우고 다시 만든다.
  if sudo test -e "$out_dir"; then sudo rm -rf "$out_dir"; note="removed incomplete artifact folder"; fi

  stage=export
  tmp="$(mktemp)"
  trap 'rm -f "$tmp" "$tmp.csv"' EXIT
  docker exec agrihungry-mysql-1 sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot -N -B agrihungry -e "$1"' sh \
    "SELECT r.source_region_code, i.product_code, DATE_FORMAT(a.price_date,'%Y-%m-%d'), a.price FROM price_daily_actual a JOIN price_region r ON r.id=a.region_id JOIN price_item i ON i.id=a.item_id WHERE a.price IS NOT NULL AND a.price>0 AND i.active=1 AND r.active=1 AND i.product_code IN ($PRODUCT_CODES)" \
    </dev/null >"$tmp" || fail "history export failed"
  rows="$(python3 - "$tmp" "$tmp.csv" <<'PY'
import csv, sys
n = 0
with open(sys.argv[1], encoding="utf-8") as f, open(sys.argv[2], "w", encoding="utf-8", newline="") as o:
    w = csv.writer(o, lineterminator="\n")
    w.writerow(["source_region_code", "product_code", "price_date", "price"])
    for line in f:
        p = line.rstrip("\n").split("\t")
        if len(p) != 4:
            sys.exit(1)
        w.writerow(p)
        n += 1
print(n)
PY
)" || fail "history csv conversion failed"
  [ "$rows" -gt 0 ] || fail "history export is empty"
  sudo install -o 10001 -g 10001 -m 640 "$tmp.csv" "$F/in/price_history-$out_name.csv" || fail "cannot place history csv"
  rm -f "$tmp" "$tmp.csv"

  stage=forecast
  # 네트워크·자격 증명 불필요. 2026-12-11 서버 실측: 132초, 최대 394MB(166조합).
  if summary="$(docker run --rm --init --network none --memory 1g --cpus 1.5 -v "$F:/data" "$ML_IMAGE" service-forecast --model "$FORECAST_MODEL" --history-csv "/data/in/price_history-$out_name.csv" --base-date "$base_date" --out-dir "/data/out/$out_name" </dev/null 2>>"$BATCH/logs/forecast-stderr.log")"; then forecast_rc=0; else forecast_rc=$?; fi
  summary="$(printf '%s' "$summary" | tail -n 1)"
  [ "$forecast_rc" = 0 ] || fail "service-forecast exit $forecast_rc"
  sudo test -f "$out_dir/forecast-batch.json" -a -f "$out_dir/forecast_artifact.json" || fail "artifact files missing"
fi

if [ "$DO_LOAD" = 0 ]; then
  stage=done; note="${note:+$note; }generated only (not loaded)"; log_line GENERATED_ONLY; echo "GENERATED_ONLY $out_dir"; exit 0
fi

stage=load
before="$(sudo sh -c "ls $REPORTS/*.result.json 2>/dev/null | wc -l")"
if ( cd "$DEPLOY" && PRICE_FORECAST_HOST_DIR="$out_dir" PRICE_LOAD_REPORT_HOST_DIR="$REPORTS" PRICE_LOAD_PRODUCTION_APPROVAL="$APPROVAL" bash dc.sh -f compose.price-forecast-load-once.yaml run --rm --no-deps -T forecast-load </dev/null ) >>"$BATCH/logs/forecast-load-output.log" 2>&1; then load_rc=0; else load_rc=$?; fi
after="$(sudo sh -c "ls $REPORTS/*.result.json 2>/dev/null | wc -l")"
if [ "$after" -gt "$before" ]; then
  outcome="$(sudo sh -c "ls -t $REPORTS/*.result.json | head -1 | xargs cat" | python3 -c 'import json,sys; d=json.load(sys.stdin); t=d.get("details") or {}; print(d.get("outcome",""), d.get("errorCode") or t.get("outcome") or "", t.get("results", ""))')"
else
  outcome="NO_RESULT_FILE"
fi
[ "$load_rc" = 0 ] || fail "forecast load exit $load_rc"
[ "${outcome%% *}" = SUCCEEDED ] || fail "forecast load result not SUCCEEDED"

stage=cleanup
# 보존: 입력 CSV 7일, 산출물 폴더 30일, 출력 로그 1MB 초과 시 끝 2000줄.
sudo find "$F/in" -mindepth 1 -maxdepth 1 -type f -mtime +7 -delete 2>/dev/null || true
sudo find "$F/out" -mindepth 1 -maxdepth 1 -type d -mtime +30 -exec rm -rf {} + 2>/dev/null || true
for f in "$BATCH/logs/forecast-stderr.log" "$BATCH/logs/forecast-load-output.log"; do
  [ -f "$f" ] && [ "$(stat -c %s "$f")" -gt 1048576 ] && { tail -n 2000 "$f" >"$f.tmp" && mv "$f.tmp" "$f"; } || true
done

stage=done
log_line LOADED
echo "LOADED forecast $base_date"
