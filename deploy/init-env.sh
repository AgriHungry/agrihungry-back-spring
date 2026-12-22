#!/usr/bin/env bash
# SCRUM-76: 배포 호스트에서 "최초 1회" prod.env와 secrets/를 만든다. 비밀 값은 여기서 생성해 파일에만 쓰고 출력하지 않는다.
# 비밀이 아닌 값은 환경 변수로 받는다(모두 필수, 추측한 기본값 없음):
#   APP_IMAGE APP_MEM_LIMIT MYSQL_MEM_LIMIT REDIS_MEM_LIMIT CADDY_MEM_LIMIT MYSQL_INNODB_BUFFER_POOL_SIZE REDIS_MAXMEMORY CORS_ALLOWED_ORIGINS
# 이미 prod.env·secrets 파일·DB 볼륨이 있으면 아무것도 바꾸지 않고 실패한다(DB 비밀번호는 최초 초기화 때만 반영되므로 다시 만들면 접속이 끊긴다).
set -euo pipefail
umask 077
cd "$(dirname "${BASH_SOURCE[0]}")"
die() { echo "init-env: $*" >&2; exit 1; }

PUBLIC_KEYS=(APP_IMAGE APP_MEM_LIMIT MYSQL_MEM_LIMIT REDIS_MEM_LIMIT CADDY_MEM_LIMIT MYSQL_INNODB_BUFFER_POOL_SIZE REDIS_MAXMEMORY CORS_ALLOWED_ORIGINS)
SECRET_FILES=(secrets/mysql_root_password secrets/mysql_backup_password)

for t in docker openssl sudo; do command -v "$t" >/dev/null || die "필요한 도구 없음: $t"; done
for k in "${PUBLIC_KEYS[@]}"; do
  [[ -n ${!k:-} ]] || die "환경 변수 $k 가 필요하다"
  [[ ${!k} != *[$' \t\r\n$"\''#]* ]] || die "$k 에 공백·따옴표·\$·# 를 쓸 수 없다"
done
[[ $CORS_ALLOWED_ORIGINS == https://* && $CORS_ALLOWED_ORIGINS != *'*'* ]] || die "CORS_ALLOWED_ORIGINS는 https:// 로 시작하는 정확한 origin이어야 한다"

[[ ! -e prod.env ]] || die "prod.env가 이미 있다. 덮어쓰지 않는다"
for f in "${SECRET_FILES[@]}"; do [[ ! -e $f ]] || die "$f 이 이미 있다. 덮어쓰지 않는다"; done
volumes=$(docker volume ls --quiet) || die "docker에 접속하지 못했다"
if grep -qx 'agrihungry_mysql-data' <<<"$volumes"; then
  die "볼륨 agrihungry_mysql-data가 이미 있다. 새 비밀은 기존 DB에 반영되지 않는다. 비밀번호 관리자의 사본으로 파일을 복구한다"
fi

done_ok=0
cleanup() { # 중간에 실패하면 이번에 만든 파일만 지워 다시 실행할 수 있게 한다.
  ((done_ok)) || rm -f prod.env prod.env.tmp "${SECRET_FILES[@]}"
}
trap cleanup EXIT

# 값은 bash 내장 printf로만 쓴다(다른 프로세스의 명령행 인자에 비밀이 나타나지 않는다).
declare -A values=()
for k in "${PUBLIC_KEYS[@]}"; do values[$k]=${!k}; done
values[DB_PASSWORD]=$(openssl rand -hex 24)
values[REDIS_PASSWORD]=$(openssl rand -hex 24)
values[JWT_SECRET]=$(openssl rand -base64 32)

declare -A seen=()
: > prod.env.tmp
while IFS= read -r line || [[ -n $line ]]; do
  line=${line%$'\r'}
  if [[ $line =~ ^([A-Z][A-Z0-9_]*)= ]] && [[ -v values[${BASH_REMATCH[1]}] ]]; then
    key=${BASH_REMATCH[1]}
    printf '%s=%s\n' "$key" "${values[$key]}" >> prod.env.tmp
    seen[$key]=1
  else
    printf '%s\n' "$line" >> prod.env.tmp
  fi
done < prod.env.example
for k in "${!values[@]}"; do [[ -v seen[$k] ]] || die "prod.env.example에 키가 없다: $k"; done
mv prod.env.tmp prod.env
chmod 600 prod.env

mkdir -p secrets
chmod 700 secrets
for f in "${SECRET_FILES[@]}"; do openssl rand -hex 24 > "$f"; chmod 600 "$f"; done

# MySQL root 비밀 파일은 컨테이너의 mysql 사용자 소유 0400(SCRUM-52 가이드 5절). 모드를 먼저 바꾸고 소유자를 바꾼다.
bash dc.sh pull --quiet mysql
image=$(bash dc.sh config --images mysql | grep -m1 '^mysql:') || die "mysql 이미지 참조를 얻지 못했다"
uid=$(docker run --rm --pull never --network none --entrypoint id "$image" -u mysql)
gid=$(docker run --rm --pull never --network none --entrypoint id "$image" -g mysql)
[[ $uid =~ ^[0-9]+$ && $gid =~ ^[0-9]+$ ]] || die "mysql 사용자 uid/gid를 확인하지 못했다"
chmod 400 secrets/mysql_root_password
sudo chown "$uid:$gid" secrets/mysql_root_password

bash dc.sh config --quiet
done_ok=1
echo "init-env: prod.env와 secrets/를 만들었다(값은 출력하지 않는다). 비밀번호 관리자에 사본을 보관한다."
