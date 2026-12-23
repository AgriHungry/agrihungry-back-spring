# SCRUM-52 BE 배포 준비 가이드 (FE Vercel + BE 단일 호스트 후보)

- 작성일 2026-12-02, 브랜치 `docs/SCRUM-52-deployment-preparation`, 기준 커밋 `0a99ecb`
- 근거: Notion D26·D28([D26·D28 첫 HTTPS 배포 주소 구조](https://app.notion.com/p/429790e5641881f98182ee0c445a5360)), D28·D29([EC2 사양과 백업·복구](https://app.notion.com/p/428790e56418817d82c1fb2ad8c07809)), [31 CI/CD 및 배포 운영](https://app.notion.com/p/41a790e56418809da8a0f0e2b3e16331), 저장소 [SCRUM-75 검토](../verification/SCRUM-75-auth-deployment-review.md)
- 저장소에 `AGENTS.md`·`CLAUDE.md`는 없다. 비밀 값·실제 계정·실제 서버 값은 이 문서와 저장소 어디에도 없다.
- **이 문서의 모든 구성은 후보안이며 어떤 서버·계정에도 적용하지 않았다.** 상태 표기: **확인**(이 저장소의 코드·설정을 읽거나 로컬에서 실행해 확인), **CI 확인(합성)**(GitHub Actions 격리 러너에서 가짜 값으로 실행된 결과. §11 "PR #28 격리 CI 증거". 실제 AWS·가비아·Vercel·브라우저·TLS와는 무관), **사용자 보고**(사용자가 알려 준 사실, 이 작업에서 재확인하지 않음), **중계 조회**(조정자가 전달한 DNS 조회 결과, 이 작업에서 재실행하지 않음), **추정/미검증**.

> **2026-12-03 갱신(SCRUM-76):** EC2 HTTPS 배포의 현재 절차는 [SCRUM-76 문서](SCRUM-76-ec2-https-deployment.md)다. 아래의 "EC2 없음", 호스트에 설치하는 프록시 예시(§6), "`AUTH_TRUSTED_PROXIES`는 빈 값"은 12-02 시점 기록이며, 새 구성은 Caddy 컨테이너와 전용 네트워크의 고정 주소를 신뢰한다. 비밀 관리·DB 계정·백업·회전(§5·§6)은 계속 유효하다.

> 후속 결과 (2026-12-23 기준): 이 문서는 2026-12-02 후보안 기록이라 "EC2 없음"·"어떤 서버에도 적용하지 않았다"·DNS 상태는 그 시점 그대로 둔다. 이후 EC2 단일 호스트 + Caddy 컨테이너 구성으로 `api.agrimate.site`에 배포돼 가동 중이고(Jira SCRUM-52 완료 2026-12-16, [SCRUM-76 문서의 후속 결과](SCRUM-76-ec2-https-deployment.md)), 운영 구조·배포·롤백 사실은 [Notion 52 발표용 기술 다이어그램](https://app.notion.com/p/43e790e5641881d4b762e6e7d9340b99)에 있다. §4·§6의 `JAVA_OPTS` 이미지 기본값 `MaxRAMPercentage=75.0`은 저장소에서 그대로지만, 운영은 SCRUM-160 부하 시험(2026-12-21) 뒤 앱 컨테이너 `APP_MEM_LIMIT` 1GiB와 `MaxRAMPercentage` 60으로 돈다([SCRUM-160 부하 시험](../verification/SCRUM-160-load-test.md)).

## 0. 현재 상태 한눈에 보기

| 항목 | 상태 | 근거 |
| --- | --- | --- |
| 도메인 `agrimate.site` | 구매 완료, 가비아 네임서버 사용 | 사용자 보고, D26·D28 페이지 |
| 호스트명 | `app.agrimate.site`(FE)·`api.agrimate.site`(BE)는 **작업 기준(승인된 방향)**. **FE 호스트를 `app`으로 할지 apex(`agrimate.site`)로 할지는 사용자와 확인 중이라 미확정**이다. 이 문서는 어느 쪽의 구체 레코드도 단정하지 않는다 | D26·D28 페이지, 조정자 중계 |
| AWS EC2 | **없음** | 사용자 보고. 이것이 사용자가 확인한 전부다(아래 운영 DB·Redis 행 참고) |
| Vercel 프로젝트 | **이 문서 초안 시점에는 "없음"으로 적었으나 현재는 사용자가 생성했다고 알려 왔다.** 프로젝트 설정·도메인 연결 상태는 이 작업에서 확인하지 않았다 | 사용자 보고(중계) |
| 가비아 DNS 레코드 | 사용자가 A·CNAME 레코드를 등록했다고 알려 옴. 중계된 1.1.1.1 조회: `agrimate.site`의 NS는 가비아 네임서버(`ns.gabia.co.kr`, `ns1.gabia.co.kr`, `ns.gabia.net`)로 조회되고, apex A와 `www` CNAME(Vercel 대상)은 응답, **`app.agrimate.site`는 NXDOMAIN**(캐시·미등록 여부 미구분). 실제 등록된 이름·대상·인증서 상태는 미확인 | 사용자 보고 + 중계 조회. 이 작업에서 재조회하지 않았다 |
| 과거 DNS 상태(해소 여부 재확인 필요) | 이 작업의 이전 세션(2026-12-02, 레코드 등록 전)에는 세 공개 리졸버에서 `agrimate.site`가 SERVFAIL이었다. 위 중계 조회가 NS를 정상 반환하므로 **과거 상태**로 본다(원인은 끝내 미확인, §8) | 이전 세션 로컬 조회 |
| BE 이미지 | `Dockerfile` 준비됨. Maven 패키징·계층 추출·`JarLauncher` 시작은 로컬(Windows)에서 확인. **`docker build`와 Linux 컨테이너 실행은 로컬에서는 하지 않았고**(Docker 엔진을 켜지 않음), PR #28의 GitHub 격리 러너(가짜 값 합성 스택)에서는 빌드·기동이 통과했다(**CI 확인(합성)**). 실제 서버에서의 빌드·기동은 아니다 | §11 |
| 운영 DB·Redis | **존재 여부를 알지 못한다.** 사용자가 말한 것은 "EC2가 없다"뿐이며, 다른 곳(관리형 서비스, 다른 인스턴스 등)에 DB·Redis가 이미 있는지는 확인된 바 없다. `deploy/compose.prod.yaml`은 **새 단일 호스트에 앱·MySQL·Redis를 함께 두는 후보**(D28 "결정완료(변경 가능)")의 초안이다 | D28·D29 페이지, 미확인 |
| OAuth·KAMIS | 이 준비에서 사용·호출하지 않음. OAuth 실험은 계속 보류. KAMIS 키는 현재 코드가 읽지 않는다(§5) | D26·D28 페이지, 코드 grep |

## 1. 누가 무엇을 하는가

### 사용자만 할 수 있는 일 (계정·결제·자원 생성·DNS 권한)

1. AWS 계정 확인, 결제 알림 설정, EC2·Elastic IP·보안 그룹 생성, SSH 키 쌍 생성(개인키는 본인 PC에만).
2. Vercel 프로젝트(생성했다고 보고됨)의 FE 저장소 연결·도메인 추가·Environment Variables 입력 상태 확인과 마무리.
3. 가비아 DNS 레코드 편집(일부 등록했다고 보고됨. 네임서버는 그대로 둔다. §8). FE 호스트(`app` 또는 apex) 결정.
4. 컨테이너 레지스트리 접근 권한(예: GitHub Packages) 및 배포용 토큰 생성, GitHub Actions Secrets 입력.
5. 모든 비밀 값(`JWT_SECRET`, DB·Redis 비밀번호, KAMIS 키 등) 생성과 EC2 입력.
6. 비용 승인과 인스턴스 사양·리전 결정(D28 구체 사양은 미결정).

### 에이전트가 준비할 수 있는 일 (이 저장소 안에서, 계정 접근 없이)

| 산출물 | 상태 |
| --- | --- |
| `Dockerfile`, `.dockerignore` | 이 변경에 포함 |
| `deploy/compose.prod.yaml`, `deploy/prod.env.example` | 이 변경에 포함 |
| 이 가이드 | 이 변경에 포함 |
| 배포 워크플로(GitHub Actions → GHCR → EC2), 프록시 설정 파일 확정 | **하지 않음**. 레지스트리 경로·EC2 접속 방식·Secrets가 정해진 뒤 별도 작업 (31 문서의 "향후 검토") |
| 실제 서버 접속, DNS 변경, 외부 계정 조작 | 하지 않음 |

## 2. 목표 구조 (작업 기준안)

```
브라우저 ── https://app.agrimate.site ──▶ Vercel (FE, 정적 SPA)
   │
   └──── https://api.agrimate.site ──▶ EC2 :443 리버스 프록시(TLS 종단)
                                          └─▶ 127.0.0.1:8080  Spring Boot 컨테이너
                                                 ├─ MySQL 8.4  (컨테이너 내부 네트워크, 호스트 포트 없음)
                                                 └─ Redis 7.4  (컨테이너 내부 네트워크, 호스트 포트 없음)
```

- 두 호스트는 같은 등록 도메인(`agrimate.site`) 아래라서 same-site다. BE는 refresh 쿠키를 `HttpOnly; Secure; SameSite=Lax; Path=/api/v1/auth`, `Domain` 없이(host-only) 내린다. 그래서 FE의 `fetch(..., { credentials: 'include' })`가 `api.agrimate.site`로 가는 재발급 요청에 쿠키가 실린다.
- **`*.vercel.app`(Preview 포함)은 `agrimate.site`와 다른 site**라서 `Lax` 쿠키가 실리지 않는다. Preview에서의 로그인 유지 검증은 이 구조로는 되지 않는다(SCRUM-75 §3). 운영 검증은 `app.agrimate.site`에서만 한다.
- FE 번들은 기본으로 `VITE_API_BASE_URL=/api/v1`(상대 경로)을 쓴다(`agrihungry-front` `.env.example`). Vercel에서는 `/api/v1`이 FE 도메인으로 가므로 **운영 값은 `https://api.agrimate.site/api/v1`처럼 절대 URL**이어야 하며, 이는 FE 담당(SCRUM-76)의 설정이다. 이 문서는 값을 대신 정하지 않는다.
- FE의 SPA 직접 접근 fallback(`vercel.json`)은 FE 저장소에 이미 병합돼 있다. 로컬 FE 클론에서 확인: `f4c97d9 [SCRUM-76] ci: Vercel SPA 직접 접근 fallback 설정 (#14)`이 `origin/dev`에 포함된다(FE `main` 포함 여부와 Vercel에 실제 배포돼 동작하는지는 확인하지 않았다). BE에서 중복 작성하지 않는다.
- FE 호스트가 `app.agrimate.site`든 apex든, 두 호스트가 같은 등록 도메인(`agrimate.site`) 아래이므로 same-site라는 위 논리는 같다. 다만 `CORS_ALLOWED_ORIGINS`는 **실제 FE origin과 정확히 일치**해야 하므로 호스트가 확정되면 `prod.env`의 값을 함께 바꾼다. 현재 관측(중계 조회)은 apex와 `www`뿐이고 FE 호스트명은 확인 전이다. `agrimate.site`·`www.agrimate.site`·`app.agrimate.site`는 서로 **다른 origin**이므로(Vercel이 하나를 다른 쪽으로 리다이렉트하더라도 브라우저가 최종적으로 머무는 origin만 해당) 실제 FE가 뜨는 origin 하나 또는 정확한 목록만 `CORS_ALLOWED_ORIGINS`에 둔다. 확정 전 예시값(`https://app.agrimate.site`)을 그대로 배포하면 FE가 CORS로 막히며(안전 쪽 실패) 확정 뒤에 반드시 바꾼다.
- 이 구조는 D26·D28이 "논의 중"인 **조건부 권장안**이다. 확정이 아니다.

## 3. 포트와 권장 인바운드 제한 (EC2 보안 그룹)

| 포트 | 용도 | 권장 인바운드 | 비고 |
| --- | --- | --- | --- |
| 443/tcp | 브라우저 → API (HTTPS) | `0.0.0.0/0` (필요하면 `::/0`) | 공개 API이므로 공개. |
| 80/tcp | HTTP → HTTPS 리다이렉트, 인증서 발급 HTTP-01 검증 | `0.0.0.0/0` | Let's Encrypt 계열을 쓰는 프록시(예: Caddy)가 80을 필요로 한다. 80을 막으면 HTTP-01 발급·갱신이 실패한다. 다른 검증 방식을 쓰면 닫을 수 있다. |
| 22/tcp | SSH | **관리자 고정 IP `/32`만**, 또는 22를 열지 않고 AWS Systems Manager Session Manager 사용 | `0.0.0.0/0` 금지. 집·카페 IP가 바뀌면 다시 설정한다. |
| 8080/tcp | Spring Boot | **열지 않는다** | `compose.prod.yaml`은 `127.0.0.1:8080`에만 바인딩한다. 프록시가 같은 호스트에서 접근한다. |
| 3306/tcp, 6379/tcp | MySQL, Redis | **열지 않는다** | 호스트 포트를 게시하지 않는다. |

아웃바운드는 기본 허용을 유지하되, 앱이 외부로 나가야 하는 곳은 HTTPS(443): 이미지 레지스트리, (켜는 경우) Cloudflare R2, KAMIS. 이 준비 작업에서는 KAMIS를 호출하지 않았다.

주의: Docker가 게시한 포트는 호스트 방화벽(ufw 등) 규칙을 우회할 수 있다. 그래서 위처럼 **게시 자체를 `127.0.0.1`로 제한**하고, 최종 방어선은 AWS 보안 그룹으로 둔다.

## 4. 프로비저닝 순서와 비용 고려

아래는 모두 사용자 작업이다. 순서를 지키면 "실제 값 없이 DNS를 먼저 바꾸는" 실수를 피한다.

1. **계정·비용 안전장치**: AWS 결제 알림(예산 알림)을 먼저 만든다. 루트 계정으로 작업하지 않고, 관리용 IAM 사용자·역할과 MFA를 쓴다. 루트 액세스 키는 만들지 않는다.
2. **리전·사양 결정(미결정)**: D28은 "단일 EC2에 Spring·MySQL(·ML 배치)"을 첫 후보로만 정했고 사양·백업 주기·복구 책임은 SCRUM-54에서 정한다. 메모리가 병목이 되기 쉽다(JVM + MySQL + Redis가 한 호스트). 최소한 확인할 것: 인스턴스 메모리, EBS 용량, 아키텍처(amd64/arm64 — 이 Dockerfile의 기본 이미지는 두 아키텍처를 제공하지만 **이미지는 서버 아키텍처에 맞게 빌드**해야 한다).
3. **EC2 생성**: 보안 그룹은 §3, 디스크는 데이터 볼륨 크기를 의도적으로 정한다. 암호화·스냅샷 정책은 D29 복구 절차와 함께 정한다.
4. **고정 공인 IP**: DNS A 레코드는 변하지 않는 주소를 가리켜야 하므로 Elastic IP를 연결하는 방안을 검토한다. **`api` 레코드는 그 값이 나오기 전에는 가비아에 입력하지 않는다**(§8).
5. **Docker 설치**와 `deploy/` 파일 배치, `prod.env`·`secrets/` 작성(§5), 메모리 한도 산정(아래), 프록시 설치(§6).
6. **Vercel**(§7) → **DNS**(§8) → **검증**(§9·§10) 순서.

### 같은 호스트의 메모리 배분 (`compose.prod.yaml`이 값을 강제한다)

한 호스트에서 JVM·MySQL·Redis·프록시·OS가 메모리를 나눈다. 한도가 없으면 한 프로세스의 폭주가 호스트 OOM killer로 다른 서비스를 죽일 수 있다. 그래서 compose는 아래 값을 **필수**로 두고, 비어 있으면 `config`·`up`이 거부한다(추측한 기본값을 넣지 않기 위해서다. 실제 사양이 정해지기 전에는 수치를 제시하지 않는다).

| 변수 | 의미 | 관계 |
| --- | --- | --- |
| `APP_MEM_LIMIT` / `MYSQL_MEM_LIMIT` / `REDIS_MEM_LIMIT` | 컨테이너별 cgroup 한도 | 세 값의 합 + 프록시 + OS·Docker가 호스트 메모리 안에 들어와야 한다 |
| `MYSQL_INNODB_BUFFER_POOL_SIZE` | InnoDB 버퍼 풀 | `MYSQL_MEM_LIMIT`보다 충분히 작게(연결·정렬 버퍼 등 풀 밖 메모리 몫). MySQL 8.4의 기본값이 호스트 메모리에 따라 정해지는지 여부는 이 작업에서 확인하지 않았으므로 기본값에 맡기지 않는다 |
| `REDIS_MAXMEMORY` | Redis 최대 메모리 | `REDIS_MEM_LIMIT`보다 작게. 정책이 `noeviction`이라 한도에 닿으면 키를 지우지 않고 쓰기를 거부한다(세션·요청 제한 쓰기 실패 → 앱 503). 한도 없이 두면 컨테이너 OOM-kill이 된다 |
| JVM | 이미지 기본 `-XX:MaxRAMPercentage=75.0`은 **`APP_MEM_LIMIT`(컨테이너 한도)** 기준이다 | 힙 외(메타스페이스·스레드 스택·직접 버퍼) 25% 여유가 충분한지는 실측 전에 알 수 없다. 첫 배포 뒤 실제 사용량을 보고 조정한다 |

이 값들의 적정선은 **미검증**이다. 스왑 설정과 EBS 용량·IOPS도 함께 정한다. 컨테이너 로그는 서비스당 10MB×3개로 회전한다(시작값, 디스크 크기 확정 후 조정).

비용 항목(금액은 이 문서에 쓰지 않는다. AWS·Vercel·가비아의 현재 요금·약관 페이지에서 직접 확인한다. 이 문서에는 가격·무료 한도 수치가 없고 어떤 무료 범위도 가정하지 않는다):

- EC2 인스턴스 사용 시간, EBS 볼륨·스냅샷, **DB 덤프 보관 저장소와 호스트 밖 사본(§6)**, **공인 IPv4(Elastic IP 포함) 과금 여부**, 아웃바운드 데이터 전송, 로그 보관(CloudWatch 등을 쓰는 경우)
- Vercel 플랜의 한도·상업적 이용 조건, 커스텀 도메인 추가 조건
- 컨테이너 레지스트리 저장·전송 한도, (이미지 저장소를 켜는 경우) R2 사용량
- 도메인 갱신 비용(가비아)
- 프리티어 적용 여부·기간은 계정마다 다르므로 **가정하지 않는다**. 계정의 Billing 화면에서 확인한다.

## 5. 비밀 값과 설정 다루기

원칙: **어떤 비밀 값도 대화, Jira, Notion, 커밋, 이미지, 로그에 넣지 않는다.** 에이전트에게 비밀 값을 보내지 않는다. 아래 위치에서 사용자가 직접 생성·입력한다.

| 값 | 생성·보관 위치 | 비고 |
| --- | --- | --- |
| `JWT_SECRET` | EC2의 `prod.env`. 생성: `openssl rand -base64 32` | 필수(폴백 없음), 디코딩 32바이트 이상. 바꾸면 발급된 토큰이 모두 무효가 된다. |
| `DB_PASSWORD`, `REDIS_PASSWORD` | EC2의 `prod.env`. 생성: `openssl rand -hex 24` | `$` 문자를 넣지 않는다(compose가 변수로 해석). `DB_PASSWORD`는 MySQL **최초 초기화 때만** 반영된다(§6 회전). |
| **MySQL root 비밀번호** | EC2의 `secrets/mysql_root_password`(파일, **mysql 컨테이너 사용자 소유 + 모드 400**, 아래 불릿). 생성: `openssl rand -hex 24 > secrets/mysql_root_password` | **`prod.env`에 넣지 않는다**(앱 컨테이너로 들어간다). 앱 컨테이너에 주입·마운트되지 않고 mysql 서비스에만 파일 시크릿으로 마운트된다. 비밀번호 관리자에 따로 보관한다(§6). |
| 백업 전용 MySQL 계정 비밀번호 | EC2의 `secrets/mysql_backup_password`(파일, 권한 600). 같은 방식으로 생성 | 최소 권한 계정용(§6). `up` 전에 파일이 있어야 한다. |
| `KAMIS_API_KEY` | 발급받은 사람이 `prod.env`에 직접 입력 | 이 작업에서는 사용·호출하지 않았다. |
| `R2_*`, `POST_IMAGE_R2_*` | 이미지 저장소를 켤 때만, 버킷·토큰 준비 후 | 기본은 `IMAGE_STORAGE=none`, `POST_IMAGE_STORAGE=none`(업로드 503). 토큰은 해당 버킷 Object Read & Write만. |
| EC2 SSH 개인키 | 본인 PC | 서버·저장소·채팅에 올리지 않는다. |
| 레지스트리 pull 토큰 | EC2에서 `docker login --password-stdin`으로 입력, **읽기 전용** 범위 | 셸 히스토리에 남지 않게 표준 입력으로 넣는다. |
| GitHub Actions Secrets(배포 자동화 시) | GitHub 저장소 Settings → Secrets | 워크플로는 아직 없다. 만들면 배포용 최소 권한 키를 따로 쓴다. |
| Vercel 환경 변수 | Vercel 프로젝트 설정 | `VITE_` 값은 **브라우저에 노출**되므로 비밀을 넣지 않는다(FE 규칙 41-7). |

- **`secrets/mysql_root_password`는 처음부터 컨테이너의 `mysql` 사용자(uid:gid) 소유 + 모드 `400`으로 둔다(관리자 소유 `600`으로 시작하지 않는다).** 근거(정적 읽기, 이 변경에서 실행·검증하지 않음): 공식 `mysql` 이미지 엔트리포인트는 root로 시작해 `MYSQL_ROOT_PASSWORD_FILE`을 읽은 뒤 `mysql` 사용자로 전환하고 같은 스크립트를 다시 실행해 그 파일을 **다시** 읽는 것으로 알려져 있고, Compose의 파일 시크릿은 호스트 파일의 바인드 마운트라 호스트의 소유자·모드가 컨테이너에서도 그대로 보인다. 그러면 관리자 소유 `600` 파일은 `mysql` 사용자가 읽지 못해 첫 초기화가 `Permission denied`로 실패한다(기동 실패이므로 안전 쪽 실패). 절차: `docker compose … pull mysql` 후 `docker run --rm --network none --entrypoint id <mysql 이미지> -u mysql`·`-g mysql`로 uid·gid를 확인하고, `sudo chown <uid>:<gid> secrets/mysql_root_password; sudo chmod 400 secrets/mysql_root_password`. `644`·`666`처럼 다른 사용자가 읽는 모드로 푸는 것으로 해결하지 않는다. 같은 소유자라 호스트 관리자는 `sudo` 없이 이 파일을 읽지 못한다(비밀번호 관리자에 따로 보관, §6). `mysql_backup_password`는 컨테이너 안에서 root(`dc exec`)로만 읽으므로 이 문제가 없고 관리자 소유 `600`이면 된다. `secrets/` 디렉터리는 `700` 관리자 소유로 둔다(Docker 데몬은 root라 디렉터리 권한과 무관하게 마운트한다고 알려져 있으나 미검증). 이 절차(와 위 가정)는 PR 전용 GitHub Actions 점검(`.github/workflows/deploy-stack-check.yml`, `scripts/ci/deploy-stack-check.sh`)이 가짜 값으로 시험한다. 격리 러너 실행(run 46890824526, 커밋 `41ac303`)에서 `mysql:8.4` 이미지의 mysql 사용자가 uid:gid 999:999로 확인됐고, 이 소유자·모드 `0400` 파일로 root 비밀번호 초기화·로그인이 통과했다(**CI 확인(합성)**, §11). 이는 해당 러너·이미지 조합의 결과일 뿐 EC2 호스트·실제 비밀 값에서 확인한 것이 아니며, 실제 서버에서는 uid:gid를 위 절차대로 다시 확인한다.
- EC2의 `prod.env`와 `secrets/` 파일은 `chmod 600`(디렉터리는 700, 위 root 비밀번호 파일 예외 외), 소유자 한 명. 생성 명령은 값을 출력하지 않으므로(`> 파일`) 화면·셸 히스토리·에이전트 출력에 남지 않는다. 저장소의 `.gitignore`는 `deploy/prod.env`와 `deploy/secrets/`를 막는다.
- 비밀번호 관리자(사용자 소유)에 root·백업·앱 DB·Redis·JWT 비밀을 따로 보관한다. 호스트 파일이 유일한 사본이면 호스트 디스크를 잃을 때 root를 복구할 수 없다. 저장소에는 `deploy/prod.env.example`만 커밋한다(비밀·크기 값은 **일부러 비워 두어** 채우지 않으면 compose가 거부한다. `REPLACE_ME` 같은 채워진 자리표시자는 잊으면 그대로 실제 비밀번호가 되므로 쓰지 않는다). `.dockerignore`는 `.env*`·`*.env`·`application-local.yml`을 빌드 컨텍스트에서 제외한다.
- `docker run --env-file`은 줄 끝 인라인 주석을 제거하지 않는다. 저장소 루트의 `.env.example`은 인라인 주석이 있으므로 **그대로 `--env-file`에 쓰지 말고** `deploy/prod.env.example`을 쓴다.
- 이미 노출된 값(채팅·커밋 등)은 즉시 교체한다. `JWT_SECRET`을 바꾸면 모든 세션이 끊긴다.
- SCRUM-75 §4-3: `APP_AUTH_COOKIE_SECURE=false` 같은 직접 override가 `prod`의 Secure를 끌 수 있다. `prod.env`에 그런 항목이 없는지 배포 전에 점검한다.

### 폴백(기본값)이 있는 설정 — 빠뜨리면 조용히 다른 값으로 기동한다

`application.yml`을 읽은 결과다(2026-12-02). "폴백 없음"만 기동 실패로 이어진다.

| 변수 | 빠뜨렸을 때 | 비고 |
| --- | --- | --- |
| `JWT_SECRET`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | **기동 실패** (폴백 없음, `JWT_SECRET`은 Base64 32바이트 미만도 실패) | |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173`으로 **조용히** 기동 → 실제 FE는 CORS로 막힘 | 예시값 `https://app.agrimate.site`는 자리표시이며 실제 FE origin이 확정되기 전에는 사실이 아니다 |
| `REDIS_HOST` / `REDIS_PASSWORD` | `localhost` / 빈 값 | 컨테이너에서는 Redis에 닿지 못해 로그인·요청 제한·헬스가 실패할 것(기동 시점 실패 여부는 미검증) |
| `AUTH_TRUSTED_PROXIES` | 빈 값 = `X-Forwarded-For` 무시 | 안전하지만 요청 제한이 전 사용자 공용이 된다(§6) |
| `KAMIS_API_KEY` | 빈 값 | **현재 코드가 이 값을 읽지 않는다**(`src/main/java`에 사용처 없음, 선언만 있음). 비워 둬도 동작이 달라지지 않는다. 연동이 생기면 그때 입력 |
| `IMAGE_STORAGE`, `POST_IMAGE_STORAGE` | `none` → 업로드 503 | 의도된 기본값 |
| `SPRING_PROFILES_ACTIVE` | 이미지 안에서는 `prod`(이미지 ENV). `application.yml` 자체의 기본은 `local` | 이미지 밖(`java -jar`)에서 실행하면 `local` |

## 6. BE 이미지·실행 (준비본)

### 이미지 빌드·실행 특성 (`Dockerfile`)

- 빌드: `eclipse-temurin:25-jdk` + 저장소의 Maven Wrapper(`./mvnw`, Maven 3.10.2는 Wrapper가 내려받음). `-DskipTests package`만 수행한다. 테스트·Spotless는 CI(`ci.yml`)가 맡는다.
- 실행: `eclipse-temurin:25-jre`, 비루트 사용자(uid 10001), Spring Boot 계층 추출(`-Djarmode=tools … extract --layers --launcher`). 시작 명령(`java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher`)은 Spring Boot 4.2.0이 실제로 만든 추출 결과를 4개 계층 순서대로 합쳐 같은 방식으로 실행해 **검증**했다(§11). `docker build`와 Linux 컨테이너 기동은 PR #28 격리 러너에서 통과했다(**CI 확인(합성)**, §11). 실제 서버에서의 빌드·기동은 미검증이다.
- **`SPRING_PROFILES_ACTIVE=prod`가 이미지 기본값**이다(프로필 누락 위험 방지). `SERVER_FORWARD_HEADERS_STRATEGY=none`도 이미지에 고정했다(아래 "신뢰 프록시").
- 포트 8080(`SERVER_PORT`). `JAVA_OPTS` 기본값 `-XX:MaxRAMPercentage=75.0`은 **컨테이너 메모리 한도(`APP_MEM_LIMIT`)의 75%**를 힙 상한으로 쓴다(§4). 바꾸려면 `prod.env`의 `JAVA_OPTS`.
- 이미지에 HEALTHCHECK는 두지 않았다(JRE 이미지에 curl 보장 없음). 헬스는 호스트에서 `curl -fsS http://127.0.0.1:8080/actuator/health`로 확인한다. `management.endpoints.web.exposure.include`는 `health,info`다.
- 기본 이미지(`eclipse-temurin:25-*`, `mysql:8.4`, `redis:7.4`)는 부동 태그다. 재현성이 필요하면 digest로 고정하는 것을 검토한다(미결정).

### EC2에서의 흐름 (아직 EC2가 없으므로 미실행)

```bash
# 개발 PC 또는 CI: 이미지 빌드·푸시 (레지스트리 경로·권한은 사용자가 정한다)
docker build -t <registry>/<name>:<tag> .
docker push <registry>/<name>:<tag>

# EC2: deploy/ 디렉터리(compose.prod.yaml, prod.env, secrets/)에서
umask 077; mkdir -p secrets
openssl rand -hex 24 > secrets/mysql_root_password      # 값이 화면에 나오지 않는다
openssl rand -hex 24 > secrets/mysql_backup_password
# prod.env의 비어 있는 값(§4·§5)을 채운다. 빈 값이 남으면 compose가 거부한다.
dc() { docker compose --env-file prod.env -f compose.prod.yaml "$@"; }
dc config --quiet            # 누락 점검. `config`만 쓰면 비밀이 출력된다. secrets/ 파일 존재는 config가 아니라 up 시점에 검사된다
dc pull mysql redis          # 앱 이미지 pull은 아래 up 전에 따로(레지스트리 로그인 후). mysql 이미지가 있어야 uid를 확인할 수 있다
# root 비밀 파일을 mysql 컨테이너 사용자 소유 400으로(§5). 값은 출력되지 않는다
img=$(dc config --format json | jq -r '.services.mysql.image')
sudo chown "$(docker run --rm --network none --entrypoint id "$img" -u mysql):$(docker run --rm --network none --entrypoint id "$img" -g mysql)" secrets/mysql_root_password
sudo chmod 400 secrets/mysql_root_password
dc pull
dc up -d
curl -fsS http://127.0.0.1:8080/actuator/health        # {"status":"UP"}
```

- 첫 기동에서 Flyway가 빈 DB에 마이그레이션을 적용한다(Flyway. JPA의 `ddl-auto: validate`는 SCRUM-93에서 없어졌다). 실패하면 앱이 올라오지 않는다.
- 이미지 참조는 태그보다 **커밋 SHA 또는 digest**를 권장한다(31 문서 롤백 정책 검토 항목). 정책은 미확정이다.
- 롤백: 이전 이미지 참조로 `APP_IMAGE`를 되돌려 `up -d`. DB 스키마가 앞으로만 가는 마이그레이션이면 앱 롤백만으로는 부족할 수 있다. 백업 복원·호환성은 SCRUM-79·D29 권장안에 따라 별도로 점검한다.
- **`docker compose down -v`와 볼륨 삭제는 DB·세션 데이터를 지운다.** `down`(볼륨 유지)과 구분한다.

### MySQL 계정·root 비밀번호·백업·복구·회전

아래 명령은 **Docker 엔진 없이 작성했고 MySQL에 대해 실행·검증하지 않았다**(셸 문법 점검과 compose 정적 해석만 했다). 복원 시험을 해 보기 전에는 백업이 있다고 보지 않는다.

**계정 구조와 이유**

| 계정 | 만드는 방법 | 권한 | 쓰임 |
| --- | --- | --- | --- |
| `root` | 최초 초기화 때 `MYSQL_ROOT_PASSWORD_FILE`(파일 시크릿) | 전체 | 계정 관리·복원만. 앱·백업 작업은 쓰지 않는다 |
| 앱 계정(`DB_USERNAME`) | 최초 초기화 때 `MYSQL_USER`/`MYSQL_PASSWORD`(prod.env) | `agrihungry` 스키마 전체(공식 이미지 동작) | 앱·Flyway. DDL 권한이 있으므로 백업에 쓰지 않는다 |
| `backup`@`localhost` | 아래 1회 명령 | `agrihungry.*`의 `SELECT, SHOW VIEW, TRIGGER`만 | `mysqldump`. 컨테이너 안 소켓 전용이라 네트워크로 접속 불가 |

- `MYSQL_RANDOM_ROOT_PASSWORD`를 쓰지 않는 이유: 비밀번호가 컨테이너 로그에 한 번 찍히고(로그 수집·보관 경로로 퍼질 수 있다) 별도 기록이 없으면 사라져 복구 수단이 없다. 파일 시크릿은 로그·`docker inspect`의 환경 설정·앱 컨테이너에 나타나지 않는다. 앱 컨테이너 환경은 `env_file: ./prod.env` 하나뿐이므로 root를 `prod.env`에 넣지 않는 한 닿지 않는다.
- **Compose 보간 vs 컨테이너 환경**: `--env-file prod.env`는 `compose.prod.yaml` 안의 `${...}`만 채운다. 앱 컨테이너가 받는 환경은 서비스의 `env_file: ./prod.env`가 따로 정하며 이때 **파일 전체**가 들어간다. 두 곳 모두 `$`를 변수로 해석하므로 비밀에 `$`를 쓰지 않는다(hex·base64 생성은 `$`를 만들지 않는다). 파일 시크릿은 어느 쪽도 거치지 않는다.
- root 비밀번호는 **데이터 디렉터리가 비어 있을 때 한 번** 적용된다. `mysql-data` 볼륨이 이미 있으면 시크릿 파일을 바꿔도 DB의 root 비밀번호는 바뀌지 않는다(회전 참고).
- `DB_PASSWORD`·`REDIS_PASSWORD`·`JWT_SECRET`은 `docker inspect`로 보인다(환경 변수이므로). 호스트의 docker 접근 권한은 root와 동등하게 다룬다.

**백업 계정 1회 생성** (첫 기동 뒤. 비밀번호가 호스트 명령행·히스토리에 남지 않도록 컨테이너 안에서 파일을 읽는다)

```bash
dc exec -T mysql sh -c 'export MYSQL_PWD="$(cat /run/secrets/mysql_root_password)"; sed "s/@PW@/$(cat /run/secrets/mysql_backup_password)/" | mysql -uroot' <<'SQL'
CREATE USER 'backup'@'localhost' IDENTIFIED BY '@PW@';
GRANT SELECT, SHOW VIEW, TRIGGER ON agrihungry.* TO 'backup'@'localhost';
SQL
```

**백업** (예시. 주기·자동화는 SCRUM-54 결정)

```bash
( umask 077; dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_backup_password)" exec mysqldump -ubackup --single-transaction --no-tablespaces --default-character-set=utf8mb4 agrihungry' | gzip > "agrihungry-$(date +%Y%m%d-%H%M%S).sql.gz" )
```

- `--single-transaction`은 InnoDB 일관 스냅샷(앱을 멈추지 않음), `--no-tablespaces`는 `PROCESS` 권한을 요구하지 않기 위해서다. 현재 마이그레이션(`src/main/resources/db/migration`)에는 트리거·프로시저·이벤트가 없다(grep 확인). 나중에 생기면 `--routines --events`와 해당 권한(`SHOW_ROUTINE`, `EVENT`)을 추가해야 덤프에 들어간다.
- 덤프에는 회원 이메일·비밀번호 해시 등 개인정보가 들어 있다. 호스트 디스크에만 두면 호스트 손실과 함께 사라진다. **호스트 밖 보관(암호화 포함)·보존 기간·복원 시험 주기·책임자는 미결정**이며 SCRUM-54·D29에서 정한다.
- 덤프에는 **계정이 들어 있지 않다**(`agrihungry` 스키마만). Redis(AOF)도 이 덤프에 포함되지 않는다. Redis 볼륨을 잃으면 저장된 인증 세션이 사라져 다시 로그인해야 할 것으로 예상하지만(`.env.example`의 "인증 유효 세션 저장소" 설명에서 추정) 동작은 검증하지 않았다.

**복구**

- *정상 복원(새 볼륨)*: 볼륨이 비어 있는 상태에서 `dc up -d mysql redis` → 초기화가 **현재의** `secrets/mysql_root_password`와 `prod.env`로 root·앱 계정을 새로 만든다 → 백업 계정을 다시 만들고 → 앱을 띄우기 **전에** 덤프를 넣는다(예: `gunzip -c <덤프> | dc exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" exec mysql -uroot agrihungry'`) → `dc up -d`. 덤프에 `flyway_schema_history`가 들어 있어 Flyway가 적용된 상태로 이어질 것으로 예상한다(미검증).
- *root 비밀번호를 잃음(파일·관리자 사본 모두 없음)*: 앱은 계속 동작한다(앱 계정만 쓴다). 응급 덤프는 앱 계정으로 가능하다. root를 되살리려면 MySQL 매뉴얼의 root 비밀번호 재설정 절차(서버를 멈추고 `--init-file` 등으로 재시작)를 같은 볼륨에 수행해야 하며, 이 절차는 이 문서에서 작성·검증하지 않았다. 그래서 관리자 사본 보관이 필수다.
- *시크릿 파일만 잃음(관리자 사본 있음)*: 같은 값으로 파일을 다시 만든다. 값이 다르면 DB의 실제 비밀번호와 어긋난다.

**회전·수명주기** (자동 회전은 없다. 노출 의심·담당자 변경·정기 점검 때 수동으로 한다)

| 값 | 방법 | 주의 |
| --- | --- | --- |
| Redis 비밀번호 | `prod.env` 변경 → `dc up -d`(redis·app 재생성) | 서버 시작 인자로 적용되며 데이터 파일에 저장되지 않는다. 재생성 동안 Redis 의존 요청이 실패한다 |
| 앱 DB 비밀번호 | **먼저** `ALTER USER`(root로 컨테이너 안에서) → `prod.env` 변경 → `dc up -d` | `prod.env`만 바꾸면 DB의 실제 비밀번호는 그대로라 앱이 접속하지 못한다. ALTER와 앱 재시작 사이 새 연결은 실패한다(유지보수 시간에) |
| root 비밀번호 | `ALTER USER`로 root 계정들 변경(공식 이미지가 만든 호스트별 계정 목록은 `SELECT user,host FROM mysql.user`로 확인) → 시크릿 파일·관리자 사본 갱신 | 파일만 바꾸면 DB와 어긋난다 |
| 백업 비밀번호 | `ALTER USER 'backup'@'localhost'` → 시크릿 파일 갱신 | |
| `JWT_SECRET` | `prod.env` 변경 → 앱 재시작 | 모든 발급 토큰이 무효가 된다 |

호스트 접근 권한자는 최소로 두고, 담당자가 바뀌면 위 값을 회전한다.

### TLS 종단 프록시 (선택은 사용자·팀 결정, 파일은 커밋하지 않음)

Notion에는 프록시 선택이 기록돼 있지 않다. 예시로 Caddy(자동 인증서 발급·갱신)를 쓰면 `/etc/caddy/Caddyfile`이 이렇게 될 수 있다. **이 예시는 Caddy 미설치 환경이라 검증하지 못했다.**

```caddyfile
api.agrimate.site {
    # springdoc은 prod에서도 켜져 있다(application.yml, 전 경로 permitAll). 공개 노출이 싫으면 프록시에서 막는다.
    @docs path /swagger-ui* /v3/api-docs*
    respond @docs 404
    reverse_proxy 127.0.0.1:8080
}
```

- Swagger UI·`/v3/api-docs`가 운영에서 공개되는지는 **실행해서 확인한 사실이 아니라 설정 읽기에서 추론한 것**이다(`SecurityConfig`가 `anyRequest().permitAll()`, `springdoc`에 prod 비활성 설정 없음). 배포 후 실제 응답으로 확인한다.
- 프록시가 요청 본문 크기를 제한하면 이미지 업로드 한도(앱 20,000,000바이트)보다 작지 않게 맞춘다. 이미지 저장소를 켜기 전에는 해당 없음.

### 신뢰 프록시와 `X-Forwarded-For` (`AUTH_TRUSTED_PROXIES`)

**코드로 확인한 사실** (`ClientIpResolver`, `AuthRateLimiter`, `AvailabilityRateLimitFilter`, `AuthController` 읽기와 단위 테스트 `ClientIpResolverTest` 실행):

- 클라이언트 IP는 기본적으로 서블릿의 `remoteAddr`(TCP 상대)다. `AUTH_TRUSTED_PROXIES`가 비어 있으면 `X-Forwarded-For`를 **전혀 읽지 않는다**.
- 값이 있으면, `remoteAddr`가 신뢰 목록(`IpAddressMatcher`, 단일 IP 또는 CIDR)에 있을 때만 `X-Forwarded-For`를 오른쪽 끝에서부터 읽어 신뢰 목록에 없는 첫 주소를 클라이언트로 쓴다. IP 리터럴이 아닌 값이 나오면 `remoteAddr`로 되돌린다. 클라이언트가 앞쪽에 붙인 값은 이 오른쪽 우선 규칙으로 무시된다 — **단, 가장 오른쪽 값을 쓰는 쪽이 신뢰 프록시일 때만** 성립한다.
- 이 IP를 쓰는 곳은 로그인(IP당 30회/15분, 비밀번호 검증 전에 예약하고 성공하면 환불)과 이메일·닉네임 가용성 조회(IP당 30회/분)뿐이다(`ClientIpResolver` 사용처 grep). 이메일별 로그인 한도(5회/15분)는 IP와 별개다.
- 코드·설정 어디에도 `server.forward-headers-strategy`나 `RemoteIpFilter` 설정이 없다(grep). 그래도 이미지는 `SERVER_FORWARD_HEADERS_STRATEGY=none`을 **명시**한다. 이 값이 켜지면 Tomcat이 사설 대역(Docker 네트워크 포함)을 기본 "내부 프록시"로 신뢰해 `remoteAddr`를 헤더 값으로 바꿀 수 있어 위 앱 로직이 무력화된다(Tomcat·Spring Boot 문서 기반 설명이며 이 환경에서 재현하지는 않았다). 환경 변수가 실제로 읽힘은 로컬 실행에서 확인했다(유효 값 `none`은 바인딩 성공, 잘못된 값은 `Failed to bind properties under 'server.forward-headers-strategy'`).

**위협**: (코드 읽기 기준) `AUTH_TRUSTED_PROXIES`에 들어 있는 출발지가 보낸 `X-Forwarded-For`는 그대로 클라이언트 IP가 된다. `X-Forwarded-For`는 클라이언트가 임의로 쓸 수 있는 값이다. 신뢰 범위를 넓히면(예: Docker 네트워크 서브넷, `172.16.0.0/12`, `0.0.0.0/0`) 그 범위 안의 어떤 출발지든 "프록시"로 취급돼 자신이 보낸 헤더가 그대로 클라이언트 IP가 된다. 결과: (1) 요청마다 가짜 IP로 바꿔 IP별 로그인·가용성 한도를 우회, (2) 특정 사용자의 IP 키를 소진시켜 그 사용자를 429로 막음. 신뢰 범위 안에는 같은 네트워크의 다른 컨테이너(침해된 MySQL·Redis 포함)와 포트에 접근하는 호스트의 모든 로컬 프로세스가 들어갈 수 있다. 또한 프록시가 클라이언트가 보낸 헤더를 덮어쓰거나 자기가 본 상대 주소를 **덧붙이지** 않고 그대로 통과시키면 신뢰 프록시를 하나만 지정해도 같은 문제가 생긴다(프록시별 동작은 이 작업에서 검증하지 못했다).

**비워 둘 때의 대가**(안전한 쪽): 프록시 뒤의 모든 요청이 프록시 한 주소로 보인다. 그러면 로그인 IP 한도(30회/15분)와 가용성 한도(30회/분)가 **전 사용자 공용**이 된다. 누군가 실패 로그인을 30회 쏘면 그 15분 동안 모든 사용자의 로그인이 IP 한도로 429가 될 수 있다(`AuthRateLimiter` 예약 스크립트 읽기 기준이며 실행 확인은 아니다).

**채우는 조건: 첫 배포는 비워 둔다. "/32 한 주소"라는 형태 자체는 안전의 근거가 아니다.**

신뢰 범위의 좁음(`/32`)이 아니라 **그 주소를 프록시만 가질 수 있다는 증명**이 안전의 근거다. 아래를 모두 증명하기 전에는 채우지 않는다.

1. **게시 포트 경유 주소는 신뢰하지 않는다(채우지 않는다).** 프록시가 호스트 프로세스(예: apt로 설치한 Caddy)이고 앱이 `127.0.0.1:8080`으로 게시되어 있으면, Docker의 NAT·userland proxy 때문에 앱이 보는 `remoteAddr`는 프록시 자신의 주소가 아니라 브리지 게이트웨이(또는 그 위의 공통 주소)로 알려져 있다(일반적으로 알려진 동작이며 이 작업에서 실행해 확인하지 않았다). 이 주소는 `127.0.0.1:8080`에 접속할 수 있는 **모든 호스트 로컬 주체**(다른 서비스, 침해된 프로세스, SSH로 들어온 다른 사용자, 그 호스트에서 도는 다른 컨테이너의 호스트 네트워크 경로)가 함께 쓰는 주소다. 이 주소를 `/32`로 넣어도 그들이 보낸 `X-Forwarded-For`가 그대로 클라이언트 IP가 된다. 호스트에 다른 프로세스가 없다는 것은 저장소·문서에서 증명할 수 없으므로 "신뢰할 수 있는 호스트라 괜찮다"는 가정으로 받아들이지 않는다. `dc down` 후 `up`으로 주소가 바뀔 수 있다는 점도 같은 방식으로 깨진다.
2. **프록시만 가질 수 있는 주소가 필요하다.** 후속 설계안(이 변경에는 구현·검증하지 않았다): 프록시를 같은 compose 안의 컨테이너로 두고, 프록시와 앱만 속한 전용 사용자 정의 네트워크에서 프록시에 고정 IP(`ipam` 서브넷 + `ipv4_address`)를 주고, 앱은 호스트 포트를 **게시하지 않으며**(프록시가 컨테이너 네트워크로 접근), MySQL·Redis는 별도 네트워크에 둔다. 그 밖에 증명해야 할 것: 그 네트워크에 다른 컨테이너가 없는지, 같은 네트워크의 다른 컨테이너가 `NET_RAW`로 출발지 주소를 위조·ARP 스푸핑하지 못하는지(기본 Docker 컨테이너는 `NET_RAW`를 가진다), 호스트에서 그 컨테이너 IP로 직접 접속해도 출발지가 게이트웨이로 보이는지. 호스트 root·docker 그룹 권한자는 어떤 경우에도 위조할 수 있으므로 호스트 접근 권한자는 신뢰 경계 안에 있다고 전제한다.
3. 프록시가 `X-Forwarded-For`에 자기가 본 상대 주소를 덧붙이거나 덮어쓰는지, 해당 프록시 문서와 실제 요청으로 확인한다(클라이언트가 보낸 값을 그대로 통과시키면 신뢰 프록시 하나만 지정해도 같은 문제가 생긴다).
4. 위 1~3을 만족하는 설계가 구현·검증되기 전까지 `AUTH_TRUSTED_PROXIES`는 **빈 값**이다. 그 대가(전 사용자 공용 한도, 위 "비워 둘 때의 대가")는 알고 받아들이는 위험이며, 요청 제한 우회·특정 사용자 소진 위조 위험보다 먼저 선택한 안전한 쪽이다. 이 위험을 줄이는 다른 수단(프록시에서의 별도 속도 제한 등)은 프록시 선택 이후 정한다.
5. 채울 수 있게 된 뒤의 검증: 서로 다른 출발지 두 곳에서 가용성 조회를 번갈아 호출해 한도가 **별도로** 카운트되는지, 그리고 위조 `X-Forwarded-For`를 호스트 로컬에서 앱 포트·프록시 경로로 직접 보냈을 때 한도 키가 바뀌지 않는지 확인한다. 이 관측은 안전을 **반증**할 수는 있어도 **증명**하지는 못한다. 증명은 위 2의 구조(출발지를 가질 수 있는 주체 목록)에서 나온다.

**ingress에 대해 이 문서가 보증하는 것과 아닌 것**: 보증(확인) — `compose.prod.yaml`은 호스트 포트를 `127.0.0.1:8080` 하나만 게시하고 MySQL·Redis는 게시하지 않는다(`docker compose config`로 확인). prod 프로필의 refresh 쿠키 `Secure`는 설정에서 항상 `true`다(`application-prod.yml`). 비보증(미검증) — 보안 그룹, 프록시 설정·헤더 동작, TLS, 실제 `remoteAddr` 값, 외부에서의 포트 차단.

## 7. FE (Vercel) — 사용자 작업

프로젝트는 사용자가 생성했다고 알려 왔다(이 작업에서 설정은 확인하지 않음). 아래는 **남은 확인 항목**이다.

1. `agrihungry-front` 저장소가 연결돼 있고 Production 브랜치가 `main`인지 확인한다(41-7).
2. Project → Settings → **Domains**에서 FE 호스트(`app.agrimate.site` 또는 apex — 사용자 결정 대기)를 추가한다. 이 화면이 **필요한 DNS 레코드(종류·값)를 직접 보여 준다.** 그 값을 §8에서 쓴다. 문서·기억 속 값(`76.76.x.x`, `cname.vercel-dns.com` 등)을 믿지 말고 화면 값을 쓴다.
3. Environment Variables에 Production 값을 입력한다(FE 규칙 41-7). API 주소 변수는 FE 설정이며 값은 실제 `api` 호스트가 연결된 뒤 확정한다. 입력 후에는 **재배포해야 적용된다**.
4. 도메인 검증: Vercel이 TXT 검증을 요구하면(예: 같은 도메인이 다른 Vercel 계정에 연결된 경우) 화면 지시대로 가비아에 TXT를 추가한다. 요구하지 않으면 필요 없다.

## 8. DNS (가비아) — 사용자 작업

### 원칙

- **네임서버는 가비아에 그대로 둔다.** 이 구성에 NS 변경은 필요 없다. Vercel·Route 53으로 NS를 옮기는 것은 이번 방향이 아니며 하지 않는다.
- **레코드의 대상 값은 실제 호스팅이 만들어진 뒤에만 정해진다.** 지금은 입력할 값이 없다.

| 호스트 | 종류 | 대상 값의 출처 | 지금 상태 |
| --- | --- | --- | --- |
| FE 호스트(`app` 또는 apex, **미확정**) | Vercel이 화면에 표시하는 종류(A 또는 CNAME) | Vercel Domains 화면 | 사용자가 A·CNAME을 등록했다고 보고. 중계 조회에서 apex A와 `www` CNAME은 응답, `app`은 NXDOMAIN. 어떤 레코드가 어떤 값으로 등록됐는지는 확인하지 않았고 이 문서는 값을 단정하지 않는다 |
| `api` | A (IPv6를 실제로 구성했을 때만 AAAA) | EC2에 연결한 Elastic IP | EC2 없음 → **값 없음** |
| (조건부) CAA | 기존 CAA 레코드가 있으면 인증서 발급 CA를 허용해야 한다 | 가비아 DNS 화면에서 현재 레코드 확인 | 미확인 |

### 과거의 SERVFAIL (현재는 재확인 대상)

이 작업의 이전 세션(2026-12-02, 사용자가 레코드를 등록하기 전)에는 `8.8.8.8`·`1.1.1.1`·`168.126.63.1`에서 `agrimate.site`가 모두 `Server failed`(SERVFAIL)였다(원인 미확인, `a.nic.site` 직접 조회는 시간 초과). 이후 조정자가 전달한 1.1.1.1 조회에서는 NS가 가비아 네임서버로 정상 조회됐다. 따라서 SERVFAIL은 **과거 상태**로 취급하고, 이 작업에서는 다시 조회하지 않았다(외부 조회 없음). 원인 후보(가설, 검증 안 함)는 DNS 존 비활성·네임서버 지정 불일치·DNSSEC DS만 있고 서명된 존 없음·등록자 인증 미완료였다. 재발하면 아래 순서로 본다.

1. 가비아 도메인 관리에서 도메인 상태(등록자 인증 메일 확인 포함)와 현재 네임서버 값을 확인한다.
2. 가비아 DNS 관리 화면에서 `agrimate.site` 존이 활성화돼 있는지 확인하고, 존에 SOA/NS가 보이는지 본다.
3. 가비아가 알려 준 네임서버 호스트로 직접 질의한다(값은 가비아 화면에서 복사): `nslookup -type=NS agrimate.site <가비아 네임서버>`
4. DNSSEC가 켜져 있으면 가비아에서 DS 설정을 확인한다(서명 없는 존에 DS가 있으면 SERVFAIL이 날 수 있다).

`app`이 NXDOMAIN인 이유는 알 수 없다. 레코드를 아직 등록하지 않았거나(FE 호스트가 apex로 갈 가능성), 음성 응답 캐시가 남았거나, 이름이 다를 수 있다. 가비아 화면에서 실제 등록 이름을 확인한다.

### 레코드를 넣은 뒤 (값이 생긴 이후)

- (`api` 레코드는 EC2가 생긴 뒤.) 작업 전에 해당 호스트의 TTL을 확인하고, 변경 직전에는 낮은 TTL을 쓰는 것을 권장한다(값은 가비아가 허용하는 범위에서).
- 전파·적용 확인: 공개 리졸버 여러 곳에서 조회한다.
  `nslookup api.agrimate.site 8.8.8.8` / `nslookup api.agrimate.site 1.1.1.1` / `nslookup app.agrimate.site 8.8.8.8` — Elastic IP·Vercel 표시 값과 일치해야 한다. 가비아 권한 서버는 바로 보이고 ISP 캐시는 TTL 만큼 늦을 수 있다. 오래된 음성 응답(NXDOMAIN) 캐시가 남을 수 있으므로 TTL이 지나기 전에 실패해도 바로 판단하지 않는다.
- **인증서는 DNS가 맞은 뒤에만 발급된다.** `api`는 프록시가 `api.agrimate.site`를 EC2 80/443으로 받아 HTTP-01 검증이 통과해야 하고, `app`은 Vercel이 도메인 검증 후 자동 발급한다. DNS가 안 맞는 상태에서 발급을 반복 시도하면 CA의 요청 한도에 걸릴 수 있다.

## 9. 배포 후 서버 쪽 확인 (EC2·DNS·TLS가 실제로 생긴 뒤)

```bash
curl -fsS https://api.agrimate.site/actuator/health                 # {"status":"UP"}
curl -sI  http://api.agrimate.site/actuator/health | head -3         # HTTPS로 리다이렉트(프록시 설정 시)
curl -s -o /dev/null -w '%{http_code}\n' https://api.agrimate.site/swagger-ui.html   # 프록시에서 막았다면 404
nslookup api.agrimate.site 8.8.8.8
```

- 보안 그룹 점검: 외부에서 `8080`·`3306`·`6379`에 연결되지 않아야 한다(`Test-NetConnection <IP> -Port 8080` 또는 `nc -vz`가 실패).
- 프로필 점검: 앱 시작 로그의 `The following 1 profile is active: "prod"`, 컨테이너 환경에 `APP_AUTH_COOKIE_SECURE`가 없음.

## 10. CORS·쿠키·브라우저 확인 (SCRUM-75 §7·SCRUM-76 체크리스트의 실환경 판)

`CORS_ALLOWED_ORIGINS=https://app.agrimate.site`는 **정확히 일치**해야 한다(스킴·호스트·포트, 끝 `/` 없음, `*` 금지). 호스트가 달라지면 값도 같이 바꾼다.

사전 요청(허용/거부) — 허용 origin은 CORS 헤더가 있어야 하고, 다른 origin은 거부돼야 한다:

```bash
curl -si -X OPTIONS https://api.agrimate.site/api/v1/auth/refresh \
  -H 'Origin: https://app.agrimate.site' \
  -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: content-type' | head -15
curl -si -X OPTIONS https://api.agrimate.site/api/v1/auth/refresh \
  -H 'Origin: https://evil.example' \
  -H 'Access-Control-Request-Method: POST' | head -8     # 거부(403 등)
```

브라우저(Chrome·Safari, 실제 `https://app.agrimate.site`)에서 DevTools → Application/Network:

- [ ] 로그인 응답 `Set-Cookie`에 `refresh_token=…; Secure; HttpOnly; SameSite=Lax; Path=/api/v1/auth`, **`Domain` 속성 없음**
- [ ] 새로고침 후 재발급(A-5) 요청에 쿠키가 실리고 200, 쿠키 값이 회전
- [ ] 로그아웃 후 쿠키 삭제(같은 속성의 만료 쿠키)와 재발급 401
- [ ] 콘솔에 CORS 오류 없음, 허용 origin 외에서는 재발급·로그아웃이 403
- [ ] `*.vercel.app`(Preview)에서는 쿠키가 실리지 않음을 **알고** 본다(기대 동작, 버그 아님)
- [ ] (프록시 뒤) 클라이언트 IP별 요청 제한이 프록시 IP 하나로 합쳐지지 않는지 `AUTH_TRUSTED_PROXIES` 점검(§6)
- [ ] OAuth 콜백은 이 준비 범위가 아니다(구현·제공자 앱·콜백 URL 등록 필요, 보류)

로컬 검증이 이미 통과한 것(SCRUM-75 §6, MockMvc·Testcontainers)은 **브라우저·TLS·실제 도메인을 증명하지 않는다.**

## 11. 이 변경의 검증 증거와 미검증 항목

실행한 검증(2026-12-02, 로컬 Windows, JDK Temurin 25.0.5.1, Spring Boot 4.2.0, Docker CLI는 있으나 **엔진에는 접속하지 않음**: compose 정적 해석은 `DOCKER_HOST`를 존재하지 않는 주소로 두고 실행해 데몬에 닿지 않게 했다):

> **정정(2026-12-02 안전 검토)**: 이전 작업자가 아래 "가이드의 셸 예시" 스텁 시험 중 의도치 않게 **이미 존재하던 로컬 MySQL에 접속**했다(조정자 보고. 어떤 계정·명령이었는지는 이 검토에서 확인하지 못했다). 그래서 이 표의 "기존 서버·DB에는 접속하지 않았다"는 서술을 삭제했고, 그 스텁 시험은 **증거로 쓰지 않는다**. 이 문서의 어떤 항목도 MySQL에 대해 실행·검증된 것이 아니다. 아래 표의 로컬 실행(패키징·시작·`ClientIpResolverTest`) 행은 이전 작업자의 보고이며 이 검토에서 다시 실행하지 않았다. 이 검토는 정적 읽기와 가짜 값 `docker compose config --quiet`(엔진 미접속, 존재하지 않는 `DOCKER_HOST`)만 수행했다.


| 검증 | 결과 |
| --- | --- |
| `./mvnw -B -q -DskipTests package` (Dockerfile 패키징 단계와 동일) | 종료 코드 0, `target/agrihungry-0.0.1-SNAPSHOT.jar` 생성 |
| `java -Djarmode=tools -jar … extract --layers --launcher --destination <빈 디렉터리>` | 종료 코드 0. 산출: `dependencies/`(`BOOT-INF/lib/*.jar`), `spring-boot-loader/`(`org/springframework/boot/loader/launch/JarLauncher.class` 포함), `snapshot-dependencies/`(비어 있음), `application/`(`BOOT-INF/classes`, `META-INF/MANIFEST.MF`). 매니페스트 `Main-Class: …launch.JarLauncher`, `Start-Class: com.agrihungry.AgrihungryApplication`, `Spring-Boot-Version: 4.2.0` |
| **시작 명령 검증**: 위 4개 계층을 Dockerfile의 `COPY` 순서(dependencies → spring-boot-loader → snapshot-dependencies → application)로 한 디렉터리에 합치고 그 디렉터리에서 `sh -c 'exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher'` 실행(가짜 값만 사용: 가짜 JWT 키, 로컬 미사용 포트 `127.0.0.1:1`의 DB URL) | `Starting AgrihungryApplication`, `The following 1 profile is active: "prod"` 후 Flyway의 DB 연결 실패(`Communications link failure`, 연결 거부)로 종료. 즉 런처가 클래스를 찾았고 앱이 Spring 컨텍스트까지 올라갔으며 실패는 의도한 DB 부재 때문이다(`127.0.0.1:1` 연결 시도 외의 대상은 이 행에서 의도하지 않았다. 위 정정을 감안해 이 행도 이전 작업자 보고로만 본다) |
| `SERVER_FORWARD_HEADERS_STRATEGY=none` 바인딩(위와 같은 실행) | `none`은 오류 없이 바인딩. 대조군으로 `bogus`는 `Failed to bind properties under 'server.forward-headers-strategy'`로 실패 → 환경 변수가 실제로 읽힌다 |
| `./mvnw -Dtest=ClientIpResolverTest test` | 통과(종료 코드 0). 신뢰 프록시 없음·비신뢰 상대·오른쪽 우선 규칙·잘못된 헤더 폴백·표기 정규화 |
| `docker compose --env-file … config`(가짜 값 임시 디렉터리, 엔진 접속 없음): 수정 전 예시 그대로 | 거부(`APP_IMAGE`가 비어 있음). 비밀·크기 값이 비어 있으면 fail-closed |
| 같은 명령, 모든 필수 값을 가짜 값으로 채움 | 성공. 게시 포트는 `127.0.0.1:8080` 하나(mysql·redis 없음), root 관련은 `MYSQL_ROOT_PASSWORD_FILE=/run/secrets/mysql_root_password`와 mysql 서비스의 secrets 마운트뿐(어느 서비스의 환경에도 root 비밀번호 값 없음), `mem_limit`·`--innodb-buffer-pool-size`·`--maxmemory`·로그 회전 반영 |
| 같은 명령, 필수 값을 하나씩 비움(`APP_IMAGE`, 세 `*_MEM_LIMIT`, `MYSQL_INNODB_BUFFER_POOL_SIZE`, `REDIS_MAXMEMORY`, `DB_PASSWORD`, `REDIS_PASSWORD`) | 8개 모두 해당 변수 이름과 함께 거부 |
| `secrets/` 파일 없이 `config` | **통과**(config는 파일 존재를 검사하지 않음) → `up` 시점에야 실패한다. 가이드 6절에 명시 |
| 가이드의 셸 예시 | `bash -n` 문법 통과(`<registry>` 자리표시 블록 제외). 백업 계정 생성·`mysqldump` 명령에 대한 가짜 `mysql`/`mysqldump` 스텁 시험은 실행 중 기존 로컬 MySQL에 접속한 사고가 있었으므로(위 정정) **증거에서 제외**한다. 이 명령들의 동작(시크릿 읽기, `@PW@` 치환, 권한 충분성)은 검증되지 않았다 |
| 기본 이미지 태그 존재 | Docker Hub 공개 읽기 API로 `eclipse-temurin:25-jdk`·`25-jre`가 amd64·arm64를 포함함을 확인 |

### PR #28 격리 CI 증거 (GitHub 합성 실행, 2026-12-02)

- 실행: [`deploy-stack-check` run 46890824526](https://github.com/AgriHungry/agrihungry-back-spring/actions/runs/46890824526), 이벤트 `pull_request`(PR #28), 기준 커밋 `41ac303`, 러너 `ubuntu-latest`, 잡 `deploy-stack` 결과 success. 단계 전부 success(`Diagnose`는 실패가 없어 건너뜀). 이 기록은 해당 실행의 로그와 결과를 읽어 옮긴 것이다(이 작업에서 워크플로를 다시 실행하거나 서버·로컬 도커에 접속하지 않았다).
- **성격: 러너에서 매 실행 새로 만든 가짜 자격 증명과 이 실행 전용 볼륨·네트워크로 띄운 합성 스택이다.** 저장소·조직 Secrets를 쓰지 않았다. 운영 값·실제 서버·계정과 무관하다.

| 점검 (로그의 PASS 항목) | 결과 |
| --- | --- |
| Dockerfile 이미지 빌드(Linux, BuildKit) | 통과 |
| 게시 포트가 app의 `127.0.0.1:8080` 하나뿐(compose 해석), 실제 바인딩도 `127.0.0.1:8080` | 통과 (러너 호스트에서의 loopback 바인딩. 외부 도달 불가의 증명은 아님) |
| root 비밀 파일: mysql uid:gid(999:999) 소유 0400, 컨테이너의 mysql 사용자가 읽음, 그 값으로 초기화된 root 로그인 성공·틀린 비밀번호 거부 | 통과 |
| 백업 비밀 파일은 root만 읽음(mysql 사용자는 못 읽음) | 통과 (파일 권한 점검만. 백업 계정 생성·`mysqldump`는 이 점검에 없음) |
| Redis: 인증 없는 요청 `NOAUTH`, 틀린 비밀번호 `WRONGPASS`, 올바른 비밀번호 `PING`=`PONG`, `noeviction`·AOF·maxmemory 설정 반영 | 통과 |
| 앱 준비: `/actuator/health` = UP, 대기 중 종료·재시작 없음 | 통과 (대기 약 7초, 한도 300초) |
| Flyway: 저장소 `V*.sql` 9개와 `flyway_schema_history` 성공 버전 목록이 정확히 일치, 이력 행 9개, 실패 0개 | 통과 |
| actuator 구성요소 `db`·`redis` 가 UP (`/actuator/health` 본문 기준) | 통과. **CI 전용 `MANAGEMENT_ENDPOINT_HEALTH_SHOW_COMPONENTS=always`를 추가한 환경에서의 결과**이며 운영 설정이 아니다. 운영 기본 설정에서 인증 없는 응답이 구성요소를 숨기는지는 이 실행으로 알 수 없다(첫 실행의 개별 경로 404 원인도 여전히 미확인) |
| app 컨테이너가 비루트(uid 10001), PID 1이 java, 로그에 prod 프로필 활성화 | 통과 |
| app 컨테이너 환경·마운트에 MySQL root·백업 비밀 없음(환경 변수 이름·마운트 기준) | 통과 |
| 종합 | 실패 항목 없음, **UNKNOWN 0개** |
| 정리(이 compose 프로젝트만) | 컨테이너·볼륨·네트워크 0개 남음 확인 |

이 증거가 **보여 주는 것**: 이 저장소의 `Dockerfile`·`compose.prod.yaml`과 점검 스크립트가, 깨끗한 Linux 러너에서 빈 DB로 MySQL 초기화(파일 시크릿)·Redis 인증·Flyway 9개 마이그레이션·앱 prod 프로필 기동·비루트 실행까지 일관되게 동작한다는 것.

이 증거가 **보여 주지 않는 것(계속 미검증)**: 실제 AWS(EC2·Elastic IP·보안 그룹·EBS·리전·사양·메모리 한도의 적정성), 가비아 DNS·Vercel 실제 상태·도메인 연결, 브라우저·쿠키·CORS 실환경, TLS 발급·프록시(Caddy 등) 설정과 헤더 동작, `AUTH_TRUSTED_PROXIES` 안전 구조, 백업 계정·`mysqldump`·복원 시험, 실제 서버 배포. 러너의 합성 실행 성공은 이들 중 어느 것도 대신 증명하지 않는다.

**검증하지 못한 것(선행 조건 포함):**

- 로컬에서의 `docker build`·컨테이너 기동·`/actuator/health` 응답: Docker 엔진을 켜지 않았다. Linux 컨테이너 빌드·기동·`/actuator/health`=UP은 위 격리 CI에서 합성 값으로 확인됐고, **실제 서버·실제 값에서는 미검증**이다. Linux에서의 `JarLauncher` 직접 실행 로그는 이 문서에 따로 없다(컨테이너 안 PID 1 java와 UP 응답으로만 간접 확인).
- `AUTH_TRUSTED_PROXIES`를 채워도 안전한 구조(프록시만 가질 수 있는 출발지 주소): 설계안만 있고 구현·검증이 없다. 그때까지 빈 값이며 요청 제한은 전 사용자 공용이다(§6).
- `MYSQL_ROOT_PASSWORD_FILE` 초기화, 파일 시크릿 마운트·소유자·권한(mysql 사용자 소유 400이 초기화에 충분한지, §5), mysql 헬스체크(`start_period` 포함), 백업 계정 생성·`mysqldump` 권한 충분성, 복원 시험. 이 중 앞의 세 가지와 Redis 인증·Flyway·actuator는 위 "PR #28 격리 CI 증거"에서 **러너의 합성 스택에 한해** 통과했다(mysql 헬스체크는 `Healthy`로 전이됨. `start_period`의 적정성은 별도 판단 없음). 백업 계정·`mysqldump`·복원은 그 점검에도 없어 **여전히 미검증**이다.
- 실제 서버에서의 `compose.prod.yaml` MySQL·Redis 기동, 앱의 prod 프로필 DB·Redis 접속, Flyway 첫 마이그레이션 실제 실행: 합성 러너에서는 통과(위 표), 실제 호스트·실제 값에서는 미실행.
- PR #28의 첫 CI 실행(run 46889861843)에서 확인된 것: 빌드, MySQL·Redis 기동, root 비밀 파일 인증, Redis 인증은 통과했다. 같은 실행에서 Flyway 점검이 앱 준비 전에 돌아 `flyway_schema_history` 테이블 없음으로 실패했고(`docker compose up --wait`는 app이 "running"이 되면 돌아오며 app에는 헬스체크가 없다), 이후 `/actuator/health`는 UP이 되었으며 `/actuator/health/db`·`/redis`는 404였다. 404의 원인은 확인하지 못했다(인증 없는 요청에는 `show-components` 기본값 `never`가 개별 경로를 숨기거나 해당 HealthIndicator가 없을 수 있다. 두 가설 모두 미검증). 이에 맞춘 수정(이후 run 46890824526에서 실행·통과, 위 "PR #28 격리 CI 증거" 참고): `scripts/ci/deploy-stack-check.sh`가 `/actuator/health = UP`(시간 한도 `APP_READY_TIMEOUT_SECONDS`, 기본 300초, app 종료·재시작 시 즉시 실패)을 기다린 뒤에만 Flyway를 점검하고, Flyway는 개수 대신 저장소 `V*.sql`의 버전 목록과 `flyway_schema_history`의 성공 버전 목록이 정확히 같은지(실패 0건, 이력 행 수 일치) 비교한다. DB·Redis 구성요소 상태는 CI 전용 `MANAGEMENT_ENDPOINT_HEALTH_SHOW_COMPONENTS=always`(운영 설정 아님)로 `/actuator/health` 본문의 `components.db`·`components.redis`를 읽고, 응답에 없으면 통과가 아니라 UNKNOWN으로 표시한다. 개별 구성요소 경로는 더 쓰지 않는다. 이 수정판은 run 46890824526에서 통과했다(Flyway 9/9, db·redis UP, UNKNOWN 0).
- 메모리 한도의 적정 값, JVM 25% 비힙 여유의 충분성.
- Caddy 설정, TLS 발급, 보안 그룹, `AUTH_TRUSTED_PROXIES`의 실제 값과 프록시의 헤더 동작.
- DNS·Vercel 현재 상태(사용자 보고와 중계 조회에만 근거), 브라우저에서의 쿠키·CORS.
- Swagger·api-docs의 운영 공개 여부(설정 읽기 추론).
- 이전 세션이 만든 "25개 항목 정적 점검 임시 스크립트"는 저장소에 없고 이번에 재실행하지 않았으므로 증거로 쓰지 않는다. 비밀 패턴은 이 변경의 새 파일에 대해 별도로 grep했다(아래 보고).

## 12. 다음 단계

1. 사용자: FE 호스트(`app` 또는 apex) 결정 → Vercel Domains 화면 값과 가비아 등록 레코드 대조 → `CORS_ALLOWED_ORIGINS`·FE API 주소 확정(§7·§8). `app`의 NXDOMAIN 원인 확인.
2. 사용자: AWS 결제 알림 → 호스트 사양 결정 → EC2·Elastic IP·보안 그룹(§3·§4). 그 사양으로 메모리 한도 값 산정.
3. 사용자: 레지스트리 경로·접근 방식과 프록시 종류를 정한다. 이후 **에이전트가** GitHub Actions 빌드·푸시·배포 워크플로, 프록시 설정 확정본, `AUTH_TRUSTED_PROXIES` 확정 절차 실행 지원, 백업 자동화(SCRUM-54 결정 후)를 준비할 수 있다(비밀은 사용자가 입력).
4. 사용자: `api` 레코드 입력 → §9·§10 확인 → 복원 시험으로 백업 확인 → D26·D28 상태 갱신은 팀 결정.
