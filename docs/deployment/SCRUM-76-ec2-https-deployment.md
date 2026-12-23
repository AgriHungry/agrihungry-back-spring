# SCRUM-76 EC2 HTTPS 배포 절차 (`api.agrimate.site`)

- 작성일 2026-12-03, 브랜치 `ci/SCRUM-76-ec2-https-deployment`, 기준 커밋 `5db08f9`(작성 시점의 `origin/dev`).
- **이 문서의 절차는 아직 어떤 서버에도 실행하지 않았다.** 검증한 것과 하지 않은 것은 9절.
- 배경·비밀 관리·DB 계정·백업·회전은 [SCRUM-52 가이드](SCRUM-52-deployment-preparation.md)를 따른다. 그 문서의 `dc ...`는 여기서 `bash dc.sh ...`이고, 프록시 후보(호스트 Caddy, 신뢰 프록시 빈 값)는 이 문서의 구성으로 대체한다.
- 전제(사용자·조정자 보고, 이 작업에서 재확인하지 않음): AgriHungry 전용 Ubuntu 24.04 EC2가 있고, `api.agrimate.site`의 권한 DNS A 레코드가 그 공인 IP를 반환하며 공개 DNS는 전파 중이다. 공개 저장소이므로 IP는 적지 않고 `<EC2_IP>`로 쓴다.
- 범위 밖: 운영 가격 API, KAMIS, OAuth, 메일 발송(A-10 비밀번호 재설정 코드는 메일 어댑터가 없어 사용 불가 응답), R2 이미지 저장소(기본 꺼짐).

> 후속 결과 (2026-12-23 기준): 위 12/3 기록(미실행, 메일 사용 불가 응답 등)은 작성 시점 그대로 두고, 이후 확인된 사실만 덧붙인다.
>
> - 배포: 운영 BE는 `api.agrimate.site`로 가동 중이다. Jira SCRUM-76은 2026-12-07, SCRUM-52는 2026-12-16에 완료됐다. 합성 계정의 가입·로그인 확인(로그인 200, 재발급 200, 로그아웃 204)도 이미 있다([SCRUM-38 선행 인수 §6](../verification/SCRUM-38-prerequisite-acceptance.md)). 2026-12-11 배포에서는 낡은 헬스체크 조건이 정상 버전을 실패로 판정해 자동 롤백이 실제로 동작했고, 조건을 고친 뒤 다시 배포했다([Notion 52 발표용 기술 다이어그램](https://app.notion.com/p/43e790e5641881d4b762e6e7d9340b99)).
> - 비밀번호 재설정 메일: 운영 BE의 메일 발송은 2026-12-04부터 켜져 있다([Jira SCRUM-28](https://rhrudals312.atlassian.net/browse/SCRUM-28) 2026-12-06 댓글). 2026-12-17 운영 QA에서 재설정 코드 메일(제목 "[agrimate] 비밀번호 재설정 코드")을 실제로 받고 재설정 흐름을 확인했다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668) 2-4~2-8).
> - OAuth·이미지: 소셜 로그인은 2026-12-10 17:26에 운영에서 켰고 같은 날 Google·네이버 로그인을 확인했다([Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글). 프로필 이미지 업로드·교체·삭제와 게시글 이미지는 2026-12-17 운영 QA에서 확인했다(Notion 51 1-14, 6-3).
> - 메모리: §3-4의 시작값 `APP_MEM_LIMIT=768m`은 SCRUM-160 부하 시험 전 값이다. 2026-12-21부터 운영은 `APP_MEM_LIMIT` 1GiB와 `MaxRAMPercentage` 60으로 돈다([SCRUM-160 부하 시험](../verification/SCRUM-160-load-test.md)). 나머지 시작값(MySQL 1g, Redis 256m, Caddy 128m)의 현재 운영 값은 확인하지 않았다.

## 1. 구성

```
인터넷 ── 80/443 ──▶ caddy (10.213.80.2) ──edge──▶ app (10.213.80.3:8080) ──default──▶ mysql, redis
                                                    └ 호스트 127.0.0.1:8080 (헬스·점검용, 외부 비공개)
```

| 파일(`deploy/`) | 역할 |
| --- | --- |
| `compose.prod.yaml` | 기존 앱·MySQL·Redis (구성 변경 없음) |
| `compose.https.yaml` | Caddy 서비스, `edge` 네트워크(고정 주소), `AUTH_TRUSTED_PROXIES=10.213.80.2/32` |
| `Caddyfile` | 인증서 발급·갱신, HTTP→HTTPS, 공개 경로 제한, 전달 헤더 덮어쓰기, 로그 가림 |
| `dc.sh` | 두 compose 파일과 `prod.env`를 항상 함께 쓰는 진입점 |
| `build-image.sh` | 체크아웃한 `origin/dev` 커밋으로 앱 이미지 빌드 |
| `init-env.sh` | 최초 1회 `prod.env`·`secrets/` 생성(비밀은 호스트에서 생성, 출력 없음) |
| `preflight.sh` | 인증서 발급 전 DNS·포트·서브넷·설정 점검(읽기 전용) |
| `smoke.sh` | 합성 계정과 위조 헤더로 공개 HTTPS 점검 |

## 2. 시작 전 확인 (AWS·DNS 콘솔, 사용자)

- [ ] 이 브랜치가 `dev`에 병합됐다(`build-image.sh`는 `origin/dev`에 포함된 커밋만 빌드한다).
- [ ] 보안 그룹 인바운드: 80/tcp·443/tcp 공개, 22/tcp는 관리자 IP `/32`만. 8080·3306·6379는 열지 않는다. 443/udp는 필요 없다(HTTP/3 끔).
- [ ] 공인 IP가 Elastic IP다. 아니면 인스턴스 중지·시작 때 IP가 바뀌어 DNS와 인증서 갱신이 깨진다.
- [ ] `api.agrimate.site`에 A 레코드만 있고 **AAAA가 없다**. CAA 레코드가 있다면 `letsencrypt.org`를 허용한다.
- [ ] 앞단에 CDN·로드밸런서를 두지 않는다(두면 3절의 신뢰 경계를 다시 설계해야 한다).
- [ ] FE origin을 정확히 정했다(`CORS_ALLOWED_ORIGINS`, 예: `https://app.agrimate.site`).
- [ ] 비밀번호 관리자가 준비됐다.

## 3. 호스트 준비와 첫 배포 (EC2에서, 순서대로)

SSH 개인키는 본인 PC에만 두고 서버·저장소·채팅에 올리지 않는다. 첫 접속의 호스트 키 지문은 EC2 콘솔의 시스템 로그와 대조한다.

### 3-1. 도구

```bash
sudo apt-get update && sudo apt-get install -y ca-certificates curl git jq openssl bind9-dnsutils
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
sudo apt-get update && sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker "$USER"   # docker 그룹은 root와 동등하다. 다시 로그인해야 적용된다.
```

설치 명령은 Docker 공식 apt 저장소 방식이다. 실행 전에 [공식 문서](https://docs.docker.com/engine/install/ubuntu/)와 대조한다. rootless Docker는 쓰지 않는다(클라이언트 출발지 주소가 보존되지 않을 수 있다).

### 3-2. 메모리·디스크

```bash
free -h; df -h /; nproc; uname -m
```

이미지 빌드(Maven·JDK 25)와 세 서비스가 같은 호스트에서 돈다. 필요한 메모리는 **측정하지 않았다**. 4GiB 미만이면 빌드 전에 스왑을 두는 것을 검토한다.

```bash
sudo fallocate -l 4G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

### 3-3. 소스와 이미지

```bash
git clone https://github.com/AgriHungry/agrihungry-back-spring.git ~/agrihungry-be
cd ~/agrihungry-be
git fetch origin dev && git checkout --detach origin/dev
bash deploy/build-image.sh        # 마지막 줄: agrihungry-be:<커밋 12자>
```

- 빌드 컨텍스트는 그 커밋의 추적 파일뿐이다. 이미지 라벨 `org.opencontainers.image.revision`에 전체 SHA가 남는다.
- 레지스트리·GitHub Secrets·저장소 접근 토큰이 필요 없다. 호스트 빌드가 메모리 부족으로 실패하면 다른 amd64/arm64(서버와 같은 아키텍처) 환경에서 같은 방식으로 빌드해 `docker save` → `scp` → `docker load`로 옮긴다.
- 기반 이미지(`eclipse-temurin:25-*`, `mysql:8.4`, `redis:7.4`)는 부동 태그라 같은 소스라도 빌드 시점에 따라 달라질 수 있다.

### 3-4. 설정과 자격 증명

아래 크기 값은 **운영 근거가 아닌 시작값**이다. 앱·MySQL·Redis 값은 CI 러너의 합성 스택이 기동한 값이고(부하 없음) Caddy 값은 추정이다. 합계(약 2.2GiB)와 OS·Docker 몫이 호스트에 들어가는지 3-2 결과로 정한다.

```bash
cd ~/agrihungry-be/deploy
APP_IMAGE=agrihungry-be:<3-3의 태그> \
APP_MEM_LIMIT=768m MYSQL_MEM_LIMIT=1g REDIS_MEM_LIMIT=256m CADDY_MEM_LIMIT=128m \
MYSQL_INNODB_BUFFER_POOL_SIZE=256M REDIS_MAXMEMORY=128mb \
CORS_ALLOWED_ORIGINS=https://app.agrimate.site \
bash init-env.sh
```

- `JWT_SECRET`·DB·Redis·MySQL root·백업 비밀번호는 `openssl rand`로 이 호스트에서 만들어 파일에만 쓴다. 명령행·화면·저장소·CI에 값이 나오지 않는다.
- 비밀번호 관리자 사본은 **본인 SSH 터미널에서만** 파일을 열어 옮긴다(`less prod.env`, `sudo less secrets/mysql_root_password`). 화면 공유·터미널 로그·에이전트 세션에서 열지 않는다.
- `prod.env`와 `secrets/`는 git 무시 대상이다. 이 디렉터리에서 `git clean -x`를 실행하지 않는다.
- `docker inspect`에는 앱 환경 변수의 비밀이 보인다. docker 접근 권한자를 최소로 둔다.

### 3-5. 앱을 먼저 비공개로 기동

```bash
bash dc.sh pull mysql redis caddy          # 앱 이미지는 로컬 빌드라 pull 대상이 아니다
bash dc.sh up -d app                       # mysql·redis 포함. caddy는 아직 띄우지 않는다
curl -fsS http://127.0.0.1:8080/actuator/health     # {"status":"UP"} (Flyway 완료까지 잠시 걸린다)
```

이어서 SCRUM-52 가이드 6절의 백업 계정 생성과 백업을 한 번 실행한다(`dc` → `bash dc.sh`).

### 3-6. DNS 점검 → 인증서

```bash
bash preflight.sh <EC2_IP>        # 권한 서버·1.1.1.1·8.8.8.8·168.126.63.1의 A 일치, AAAA 없음, 80/443, 서브넷, prod.env
```

- **실패가 하나라도 있으면 Caddy를 띄우지 않는다.** 전파 중이면 TTL이 지난 뒤 다시 실행한다. DNS가 맞지 않은 채 발급을 반복하면 CA 실패 한도에 걸린다.
- (권장) 첫 발급은 시험 CA로 80/443 도달성을 확인한다: `prod.env`에 `ACME_CA=https://acme-staging-v02.api.letsencrypt.org/directory` → `bash dc.sh up -d caddy` → `bash dc.sh logs --tail 50 caddy`에서 `certificate obtained successfully` → `curl -kfsS https://api.agrimate.site/actuator/health`. 확인 후 `ACME_CA=`로 비우고 `bash dc.sh up -d caddy`(환경이 바뀌어 다시 만들어진다).

```bash
bash dc.sh up -d
bash dc.sh logs --tail 50 caddy    # certificate obtained successfully
bash dc.sh ps
```

발급 실패 시: 로그의 challenge 오류 확인 → 보안 그룹 80/443 → DNS(A·AAAA·CAA) 순으로 보고, 원인을 고치기 전에는 `bash dc.sh stop caddy`로 재시도를 멈춘다. `caddy-data` 볼륨은 지우지 않는다.

## 4. 외부에서 확인 (점검 PC, PowerShell)

```powershell
nslookup api.agrimate.site 1.1.1.1; nslookup api.agrimate.site 8.8.8.8
foreach ($p in 80,443,8080,3306,6379,2019) { "{0} {1}" -f $p, (Test-NetConnection api.agrimate.site -Port $p -WarningAction SilentlyContinue).TcpTestSucceeded }
# 기대: 80·443 True, 나머지 False
curl.exe -sSI http://api.agrimate.site/actuator/health     # 308, Location: https://...
curl.exe -sS  https://api.agrimate.site/actuator/health    # -k 없이 {"status":"UP"} = 공인 인증서 신뢰
curl.exe -s -o NUL -w "%{http_code}`n" https://api.agrimate.site/swagger-ui.html   # 404
```

## 5. 합성 계정 점검과 클라이언트 IP 확인

```bash
cd ~/agrihungry-be/deploy && bash smoke.sh https://api.agrimate.site https://app.agrimate.site
```

가입 → 틀린 비밀번호 401 → 로그인(쿠키 속성) → 내 정보 → 다른 Origin 재발급 403 → 재발급 → 로그아웃 → 재발급 401, 비공개 경로 404, CORS, 위조 `X-Forwarded-For` 우회 불가를 확인한다. 비밀번호·토큰·쿠키는 700 임시 디렉터리에만 두고 끝나면 지운다.

**출발지 주소 보존 확인(실제 서버에서만 가능, 필수):** `smoke.sh`는 "위조로 한도를 나눌 수 없음"만 본다. 모든 사용자가 한 한도를 공유해도 통과한다.

1. PC에서 한 번 요청하고 `bash dc.sh logs --tail 20 caddy`의 `request.client_ip`가 **PC의 공인 IP**인지 본다. `10.213.80.1` 같은 사설 주소면 출발지가 보존되지 않은 것이다. 로그인 IP 한도가 전 사용자 공용이 되므로 원인을 찾기 전에는 공개하지 않는다.
2. PC에서 한도를 다 쓴다: `1..31 | % { curl.exe -s -o NUL -w "%{http_code} " "https://api.agrimate.site/api/v1/members/email-availability?email=probe%40example.invalid" }` → 마지막이 429.
3. 1분 안에 다른 회선(휴대전화 데이터)에서 같은 주소를 열어 429가 **아닌지** 본다.

## 6. 프록시 신뢰 경계와 요청 제한 검토

| 위협 | 대응 | 근거 |
| --- | --- | --- |
| 클라이언트가 `X-Forwarded-For`를 위조해 IP 한도 우회·타인 한도 소진 | Caddy가 TCP 상대 주소로 **덮어쓴다**. `Forwarded`·`X-Real-IP`는 제거 | 로컬 Caddy 2.11.9 시험(9절) |
| 프록시 외의 출발지가 신뢰됨 | 신뢰는 `10.213.80.2/32` 하나. 게이트웨이·app·default 네트워크 주소는 비신뢰 | `ClientIpResolverTest` |
| 호스트 로컬·다른 컨테이너가 app에 직접 접속 | 그 상대는 Caddy 주소가 아니므로 헤더 무시 | 코드·구성. 컨테이너 실측은 CI(미실행) |
| 서블릿 컨테이너가 `remoteAddr`를 헤더로 바꿈 | `SERVER_FORWARD_HEADERS_STRATEGY=none`을 이미지와 compose에 고정 | 구성 |
| `prod.env`의 값으로 신뢰 범위가 넓어짐 | compose `environment`가 `env_file`보다 우선. `preflight.sh`가 위험한 override 키 거부 | compose 정적 해석 |
| Swagger·api-docs·actuator 노출 | `/api/v1/*`와 `/actuator/health`만 프록시, 나머지 404 | 로컬 Caddy 시험 |
| 로그에 이메일·토큰·쿠키 | 접근·오류 로그의 쿼리·헤더 제거 | 로컬 Caddy 시험(오류 로그 포함) |

적용되는 한도(코드 기준): 로그인 실패 이메일 5회/15분 **또는** IP 30회/15분, 가용성 조회 IP 30회/분, 비밀번호 변경 확인 회원 5회·IP 30회/15분, 재설정 코드 이메일 3회/15분·IP 20회/시간. Redis 장애 시 503(제한 없이 통과하지 않음).

**남는 위험(이 변경으로 해결하지 않음):**

- 이메일 한도는 IP와 무관하다. 남의 이메일로 5번 틀리면 그 계정은 해당 15분 창 동안 로그인이 429다(D04 설계).
- 같은 NAT 뒤 사용자는 IP 한도를 공유한다.
- **가입(`POST /api/v1/members`)에는 요청 제한이 없다.** 대량 가입과 bcrypt CPU 소모가 가능하다. 표준 Caddy에는 속도 제한 모듈이 없고 대량 트래픽(DoS) 방어도 없다. 필요하면 앱 제한 추가를 별도 작업으로 정한다.
- 호스트 root·docker 그룹 권한자, 침해된 Caddy 컨테이너는 출발지를 위조할 수 있다(신뢰 경계 안).
- AAAA 레코드, CDN·ALB, rootless Docker, Docker userland proxy를 거치는 경로가 생기면 이 경계는 다시 검증해야 한다.

## 7. 합성 계정 뒤처리

탈퇴 API가 없어 `smoke-…@example.invalid` 계정이 남는다(작성 당시 기준이다. 탈퇴 API(M-6)는 이후 생겼지만 `smoke.sh`는 호출하지 않으므로 지금도 계정이 남는다). 무작위 비밀번호는 버려지고 메일도 발송되지 않는다. 비활성화가 필요하면(운영 DB 쓰기이므로 담당자가 결정, 백업 후):

```bash
bash dc.sh exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot agrihungry' <<'SQL'
UPDATE member SET status = 'WITHDRAWN', withdrawn_at = NOW(6)
 WHERE status = 'ACTIVE' AND email LIKE 'smoke-%@example.invalid';
SQL
```

이 SQL은 실행해 검증하지 않았다.

## 8. 접근·업데이트·롤백

**접근**: 관리 접속은 SSH(관리자 IP만). 비공개 경로(Swagger 등)는 터널로 본다: `ssh -i <개인키> -L 8080:127.0.0.1:8080 ubuntu@<EC2_IP>` → `http://localhost:8080/swagger-ui.html`.

**공개 차단(긴급)**: `bash dc.sh stop caddy`(앱·DB는 유지, loopback 점검 가능). 재개는 `bash dc.sh start caddy`. 호스트에 접속할 수 없으면 보안 그룹에서 80/443을 닫는다. 첫 배포에는 되돌릴 이전 버전이 없으므로 이것이 롤백이다.

**업데이트**:

```bash
cd ~/agrihungry-be/deploy
grep '^APP_IMAGE=' prod.env        # 이전 태그를 기록한다
# SCRUM-52 가이드 6절의 백업을 먼저 실행한다
git fetch origin dev && git checkout --detach origin/dev && bash build-image.sh
nano prod.env                      # APP_IMAGE=새 태그
bash dc.sh up -d
bash dc.sh up -d --force-recreate caddy     # Caddyfile이 바뀐 경우
curl -fsS http://127.0.0.1:8080/actuator/health && bash smoke.sh https://api.agrimate.site <FE origin>
```

**앱 롤백**: `prod.env`의 `APP_IMAGE`를 이전 태그로 되돌리고 `bash dc.sh up -d app`. 배포 파일은 현재 체크아웃 그대로 둔다.

- 먼저 `git diff --stat <이전 SHA> <새 SHA> -- src/main/resources/db/migration`을 본다. 비어 있지 않으면 앱만 되돌려도 된다고 가정하지 않는다(스키마는 앞으로만 간다. 복원이 필요할 수 있다).
- 이전 이미지를 지우지 않는다(`docker image prune -a` 주의).
- `bash dc.sh down -v`와 볼륨 삭제는 DB·세션·인증서를 지운다.
- 설정만 되돌릴 때: `git checkout <이전 SHA> -- deploy/Caddyfile` 후 `bash dc.sh up -d --force-recreate caddy`.

### 8-1. 게시글 품목을 가격 카탈로그로 (SCRUM-82)

운영에서 품목을 단 글(P-4)이 404 `ITEM_NOT_FOUND`로 거절되는 것을 푼다. FE가 쓰는 가격 카탈로그(I-1)의 `itemId`로 게시글 품목을 검증하게 하는 설정이다. 이 절은 절차만 적는다. **적용은 사용자 승인 뒤에 한다.** 앱 이미지는 `prod` 거부를 없앤 커밋(SCRUM-82) 이후여야 한다. 이전 이미지는 이 값이 있으면 기동하지 않는다.

**전달 경로(코드·compose 확인, 운영 호스트에서는 미실행):** `prod.env` 전체가 `env_file: ./prod.env`로 app 컨테이너 환경에 들어가고 `compose.https.yaml`의 `environment`는 `AUTH_TRUSTED_PROXIES`·`SERVER_FORWARD_HEADERS_STRATEGY`만 덮는다. 그래서 `APP_COMMUNITY_ITEMSOURCE=price-catalog` 한 줄이면 compose 수정 없이 전달된다. Spring이 `APP_COMMUNITY_ITEMSOURCE`를 `app.community.item-source`로 묶는 것은 `ItemSourceSelectionTest.environmentVariableBinds`가 확인한다. `restart`로는 파일 변경이 반영되지 않으므로 app을 다시 만든다(`up -d`).

**켜기 전 확인(모두 만족해야 한다)**
- 가격 조회 API가 이미 켜져 있다: `APP_PRICE_READAPI_ENABLED=true`, `APP_PRICE_READAPI_AVAILABILITY_SOURCE=service-list`, `APP_PRICE_READAPI_DATAORIGIN=kamis`. 꺼져 있으면 앱이 기동하지 않는다.
- `prod.env`에 다른 `APP_COMMUNITY*` 키가 없다(특히 `APP_COMMUNITY_ITEMS_*`와 함께 지정하면 기동 실패). `bash image-env.sh check`는 이 한 줄만 허용하고 다른 `APP_COMMUNITY*` 키는 거부한다.
- 기존 글의 `item_id`를 다시 센다(읽기 전용): `SELECT COUNT(*) FROM post WHERE item_id IS NOT NULL;`. 2026-12-07 조회는 `post` 2행 중 0건이었다. 0이 아니면 켜지 말고 그 ID가 `price_item`의 어느 품목인지부터 대조한다(`docs/price/price-read-api.md` 7장).
- `price_item`에 활성 품목이 있다(2026-12-07: id 101·102).
- 켜기 전 백업(SCRUM-52 가이드 6절)을 한다.

**켜기**
```bash
cp prod.env secrets/prod.env.before-itemsource      # 되돌릴 사본(모든 비밀이 들어 있다. 권한 600 유지, 끝나면 지운다)
echo 'APP_COMMUNITY_ITEMSOURCE=price-catalog' >> prod.env
bash image-env.sh check                              # 이미지 설정 점검. 이 키 한 줄은 통과한다
bash dc.sh up -d app
bash dc.sh logs --tail 50 app                        # 기동 실패면 메시지가 원인을 말한다(조회 API가 꺼짐 등)
```
확인: `GET /items`(I-1)의 `itemId`로 품목을 단 글 작성(P-4)이 201이고 응답·목록의 `item`이 같은 이름으로 내려온다. 없는 `itemId`는 404 `ITEM_NOT_FOUND`다.

**되돌리기:** `prod.env`에서 `APP_COMMUNITY_ITEMSOURCE` 줄을 지우고 `bash dc.sh up -d app`. 설정이 없으면 `config`(기본, 운영에서는 빈 목록)로 돌아간다. 코드로 확인한 동작: 그동안 쓴 글의 `item_id`는 DB에 그대로 남고, 조회에서는 카탈로그에 없는 ID라 `item: null`로 내려가며(`PostQueryService`) `?itemId=` 필터는 저장 값으로 계속 걸린다. `itemId`를 명시한 새 글·수정은 다시 404다. 글이 삭제되거나 값이 지워지지는 않으므로 다시 켜면 이름이 돌아온다. 앱 이미지를 SCRUM-82 이전으로 되돌릴 때는 **먼저 이 줄을 지운다**(이전 이미지는 이 값에서 기동을 거부한다).

재부팅 후에는 `restart: unless-stopped`로 올라온다. 첫 배포 뒤 재부팅 시험을 한 번 하고 3-5·4절 헬스를 확인한다.

## 9. 이 변경의 검증 증거 (2026-12-03, 로컬 Windows)

사용자 EC2, 로컬 Docker 엔진, 기존 DB·Redis에는 접속하지 않았다(`DOCKER_HOST`를 닫힌 주소로 두었다). 운영 가격 API·KAMIS·OAuth는 호출하지 않았다.

| 검증 | 결과 |
| --- | --- |
| `./mvnw spotless:check`, `ClientIpResolverTest`·`RefreshCookieFactoryTest`(Docker 불필요) | 통과(8개 테스트) |
| Caddy 2.11.9 `validate`·`adapt`(공식 릴리스, 체크섬 확인) | 통과. 명시한 `header_up X-Forwarded-For`에 "Unnecessary" 경고(의도) |
| 로컬 Caddy + 가짜 upstream(loopback): 위조·중복 전달 헤더 | upstream에는 실제 상대 주소 하나만 도달 |
| 같은 구성: 비공개 경로·경로 우회 표기, 본문 크기 | 비공개 경로 404, 20,100,000바이트 통과·22,000,000바이트 413. 대소문자만 다른 `/API/V1/...`는 프록시를 통과해 앱 라우팅에 맡겨진다 |
| 같은 구성: 접근·오류 로그의 가짜 토큰·쿠키·이메일 | 남지 않음 |
| `localhost` 주소의 TLS | Caddy 내부 CA 발급, HTTP 308 리다이렉트 확인. Windows curl의 내부 CA 검증은 폐기 확인 오류로 끝까지 하지 못했다(CI에서 확인할 항목) |
| `smoke.sh` 대 가짜 upstream | 프록시 경유 통과, 프록시 없이 직접(위조 헤더를 믿는 대역)은 실패 → 점검이 차이를 잡는다 |
| compose 병합 해석(가짜 값) | 게시 포트 app `127.0.0.1:8080`, caddy `0.0.0.0:80/443`뿐. `env_file`에 `0.0.0.0/0`을 넣어도 app은 `10.213.80.2/32`. `CADDY_MEM_LIMIT` 비면 거부 |
| `init-env.sh`·`preflight.sh`(docker·sudo·dig·ss·ip 대역) | 덮어쓰기·기존 볼륨·누락 값 거부, 비밀 미출력, 실패 조건 검출 |
| ShellCheck 0.11.0 (`deploy/*.sh`, 새 CI 스크립트) | 통과 |

**미검증:** 실제 EC2의 설치·빌드·기동, `build-image.sh`의 실제 빌드, `init-env.sh`의 실제 mysql 이미지·`chown`, 컨테이너 네트워크의 고정 주소와 출발지 보존, 공개 CA 발급·갱신, 보안 그룹, DNS 전파, 브라우저·FE 연동, 백업·복원, 부하와 메모리 값. 새 CI `https-stack-check`(실제 앱 + Caddy + 합성 계정)는 **푸시하지 않아 한 번도 실행되지 않았다.** PR을 열면 결과를 확인한 뒤 배포한다.
