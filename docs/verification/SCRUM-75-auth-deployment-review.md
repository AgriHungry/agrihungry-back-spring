# SCRUM-75 BE 인증 배포 준비 검토

> 후속 결과 (2026-12-23 기준): 아래 "운영/스테이징 HTTPS 미검증"·"OAuth 콜백 API 미구현"·"저장소에 배포 워크플로·Dockerfile 없음"은 2026-12-02 검토 시점의 기록이며 그대로 둔다. 이후 Dockerfile·`deploy/`·배포 문서가 추가됐고, 운영은 FE `app.agrimate.site`(Vercel)와 API `api.agrimate.site`(EC2, Caddy)로 가동 중이다([SCRUM-76 문서](../deployment/SCRUM-76-ec2-https-deployment.md)). Google·네이버 OAuth 콜백은 SCRUM-25에서 구현됐고 2026-12-10에 운영에서 켠 뒤 로그인을 확인했다([SCRUM-25 롤아웃](../deployment/SCRUM-25-oauth-rollout.md), [Jira SCRUM-52](https://rhrudals312.atlassian.net/browse/SCRUM-52) 2026-12-16 댓글). 2026-12-17~18 운영 QA에서는 이메일 가입·로그인·새로고침 유지·로그아웃·비밀번호 재설정과 Google 가입·로그인·탈퇴를 브라우저로 확인했고 네이버 흐름은 실행하지 않았다([Notion 51 통합 QA 점검표](https://app.notion.com/p/439790e5641881cd9883d81161428668)).

- 기준: `origin/dev` `424d449`, 검토일 2026-12-02, 담당 Lee
- 범위: 소스·README·`.env.example`·계약 문서 검토와 로컬 테스트. Java·설정은 바꾸지 않았다. `.env`·비밀 값은 읽지 않았고, 배포 환경에는 접속·변경하지 않았다.
- 절차: 저장소에 `CLAUDE.md`·`AGENTS.md`는 없다. ECC는 이 BE 저장소에 설치돼 있지 않아, 형제 저장소 `agrihungry-ml/.claude`의 고정본(revision `4adeee6732a12d1540f49a4d50a38ce8c97f9a53`, `verification-loop/SKILL.md` SHA-256 일치 확인)을 읽고 테스트·diff 검토·대상 환경 분리 보고만 적용했다. 전체 build·lint·coverage 단계는 실행하지 않았다.

## 결론

| 항목 | 상태 |
| --- | --- |
| 로컬 인증(로그인·재발급·로그아웃·쿠키·CORS) | **로컬 테스트 통과** |
| 운영/스테이징 HTTPS 동작 | **미검증** (D26·D28 Notion 상태 ‘논의 중’, 미확정. 검토 시점(2026-12-02)에는 ‘보류’·도메인 선택 전이었으나 이후 `agrimate.site` 구매로 도메인 미확보 보류는 해제됐다. 구체적 FE/API 호스트·DNS 관리·인증서·배포·CORS/쿠키 정책·실제 브라우저 확인은 아직 검증하지 않았다. 실제 URL·계정 없음) |
| OAuth 콜백(A-7·A-8) | **준비 안 됨** (API 미구현) |

## 1. 확인한 설정 (소스·문서 근거)

`R` = `src/main/resources`, `J` = `src/main/java/com/agrihungry/auth`

| 항목 | 동작 | 근거 |
| --- | --- | --- |
| 프로필 | `SPRING_PROFILES_ACTIVE` 미지정 시 **`local`** | `R/application.yml:6`, `README.md` "공통 참고" |
| Secure 쿠키 | 기본 `true`, `local`은 `AUTH_COOKIE_SECURE`(기본 `false`), `prod`는 `true` | `R/application.yml:115,123-127`, `R/application-prod.yml:11` |
| 환경 예시 | `local`, `AUTH_COOKIE_SECURE=false`, `CORS_ALLOWED_ORIGINS=http://localhost:5173`, `AUTH_TRUSTED_PROXIES` 비움 | `.env.example` |
| 허용 Origin | 쉼표 구분, 끝 `/` 하나 제거 후 정확 일치. 비었거나 `*` 포함 시 기동 실패. 기본값 `http://localhost:5173`은 프로필 공통 | `J/config/AllowedOrigins.java`, `R/application.yml:53` |
| CORS | `/api/v1/**`, credentials 허용, `Retry-After`·`Location` 노출 | `J/config/SecurityConfig.java` |
| refresh 쿠키 | `refresh_token`, `HttpOnly; SameSite=Lax; Path=/api/v1/auth`, `Domain` 없음, 14일. `SameSite`는 코드 고정 | `J/controller/RefreshCookieFactory.java`, `R/application.yml:110-117` |
| 재발급(A-5) | 정확한 `Origin` 필수(403), JSON `{}`, 성공 시 회전. 401(`AUTH_UNAUTHORIZED`·`AUTH_REFRESH_REUSED`)만 쿠키 삭제, 503은 유지 | `J/controller/AuthController.java`, `J/security/CredentialedRequestFilter.java` |
| 로그아웃(A-6) | refresh 쿠키가 있으면 `Origin` 필수. 현재 기기 세션만 폐기, 204에서 같은 속성으로 쿠키 삭제, 400·503은 유지(D05) | 위 두 파일, `docs/db/member-auth.md` "로그아웃 자격 증명" |
| 로그인 | 기존 쿠키의 이전 세션은 폐기하지 않음(TTL 만료) | `docs/db/member-auth.md` §2 ‘남은 작업·주의’ |

## 2. 로컬 HTTP와 HTTPS 배포

| | 로컬 | 배포(HTTPS) |
| --- | --- | --- |
| 프로필 | `local` | `prod`를 **명시해야 함** |
| 쿠키 `Secure` | 꺼짐 | 켜짐 |
| FE↔BE | `localhost:5173`↔`localhost:8080`: same-site, cross-origin | same-site 여부는 FE·API 호스트 배정에 달림(`agrimate.site` 하위 도메인 방향은 수용됐으나 구체 호스트·DNS·배포 미확인) |
| Origin | 기본값 | 실제 FE origin(`https://…`)을 `CORS_ALLOWED_ORIGINS`에 지정 |

README에는 HTTPS·`prod` 배포 절차가 없다. 저장소에는 배포 워크플로·Dockerfile도 없고, `R/application-prod.yml` 주석만 EC2 `docker run --env-file`을 언급한다.

## 3. D26 · 운영 주소 구조: 논의 중

검토 시점(2026-12-02)의 기록은 ‘도메인 선택 전까지 보류’였다(과거 기록). 이후 사용자가 `agrimate.site` 구매를 전달했고, 코디네이터(master)가 Notion을 직접 확인해 도메인 미확보 보류가 해제되고 상태가 ‘논의 중’으로 갱신됐음을 확인했다. 같은 사이트 하위 도메인 방향은 수용됐지만 구체적 FE/API 호스트명, DNS 관리, 인증서, 배포, CORS/쿠키 정책, 실제 브라우저 확인은 **모두 미검증**이다. 따라서 D26·D28은 **미확정**이며 전체가 완료된 것이 아니고, same-site HTTPS 구성은 확정이 아닌 **조건부 권장안**이다. OAuth 추가 실험은 계속 보류한다.

- [15 설계 착수 전 결정 사항 · D26](https://app.notion.com/p/15-41c790e5641881bc85c8da389def8533): "방향 미정". 운영 FE·API에 같은 사이트의 HTTPS 커스텀 도메인을 구성할 수 있으면 A안(HttpOnly 쿠키)을 우선 적용하는 방향이며, W38에서 도메인 확보·허용 Origin·credentials·CSRF·실제 브라우저 로그인/재발급/로그아웃을 확인한 뒤 확정한다. 조건을 충족하지 못하면 B안(응답 본문)을 별도 검토한다. 로컬은 HttpOnly 쿠키를 유지한다.
- [D26·D28 · 첫 HTTPS 배포 주소 구조](https://app.notion.com/p/D26-D28-HTTPS-429790e5641881f98182ee0c445a5360): 현재 상태 **논의 중**(코디네이터가 직접 확인·갱신, 이 문서 작성자는 재조회하지 않음). 검토 시점(2026-12-02)의 과거 기록은 ‘보류’로, 도메인 선택 전까지 HTTPS 주소 구조 결정과 실제 통합 배포 검증을 보류하고 도메인과 FE·API 주소가 정해지면 권장안을 다시 확인한다고 적고 있었다. 도메인 구매로 이 보류 사유는 해소됐으나, 구체 호스트·DNS·인증서·배포·CORS/쿠키 정책·브라우저 검증이 남아 있다.
- 저장소 문서(`docs/db/member-auth.md` §2 refresh token 설명의 D26 문장)도 운영 전달 방식을 D26 확정 전까지 미확정으로 적는다.
- 코드의 `SameSite=Lax`·host-only 쿠키는 권장안(A안)과 맞는다. FE와 API가 cross-site(예: `*.vercel.app`과 별도 EC2 도메인)면 `Lax` 쿠키가 FE의 재발급 `fetch`에 실리지 않으며, B안 등 재결정과 코드 변경이 필요하다.

## 4. 배포 전 위험 (코드·설정에서 추론, 실환경 재현 안 함)

1. **프로필 누락**: `SPRING_PROFILES_ACTIVE`를 빠뜨리면 `local`로 떠서 `Secure`가 꺼진다.
2. **Origin 누락**: `prod`에서 `CORS_ALLOWED_ORIGINS`를 지정하지 않아도 기동하며 `http://localhost:5173`을 허용한다. 실제 FE의 재발급은 403이 된다.
3. **강제 Secure의 한계**: `AUTH_COOKIE_SECURE`는 `prod`에 영향이 없다. 다만 Spring 설정 우선순위상 `APP_AUTH_COOKIE_SECURE=false` 같은 직접 override는 `application-prod.yml`보다 우선하므로, "환경 변수로 끌 수 없다"는 주석은 env 파일 점검으로 보완해야 한다(테스트하지 않음).
4. **프록시 IP**: TLS 프록시 뒤에서 `AUTH_TRUSTED_PROXIES`가 비면 모든 사용자가 프록시 IP의 로그인·가용성 제한을 공유한다. 실제 프록시 주소·`X-Forwarded-For` 동작 확인이 필요하다.
5. **테스트 공백**: `prod` 프로필의 인증 쿠키 `Secure`, `AllowedOrigins`의 빈 값·`*` 기동 실패를 직접 확인하는 인증 테스트는 찾지 못했다.

## 5. OAuth 콜백 준비 상태

- `src/main/java`에 `/auth/oauth2/**`(A-7·A-8·A-9·A-13·A-14, M-15·M-16) 컨트롤러가 없고, OAuth client 의존성·환경 변수·redirect URI 설정도 확인되지 않았다. `pom.xml`의 `spring-security-oauth2-jose`는 JWT용이다.
- 있는 것은 `social_account` 스키마·도메인(`docs/db/member-auth.md`, `member/domain/SocialAccount.java`)뿐이다.
- 35 API 명세 v2(2026-11-28 시점 [사본](https://app.notion.com/p/bc14fda927ee8275bc83815a603a0ab3)을 조회)의 콜백 계약(FE 302, 성공 시 쿠키 후 A-5, URL에는 상태만)은 검토안이다. state 검증·가입 증명 전달·제공자 재인증은 "구현 전 확인"이다.
- 따라서 콜백 URL·제공자 콘솔·실계정 검증은 모두 **미수행**이며, 구현 전에는 검증할 대상이 없다.

## 6. 로컬 테스트 증거

JDK 25(Temurin 25.0.4), Docker(Testcontainers MySQL·Redis):

```bash
./mvnw -B test -Dtest='AuthIntegrationTest,RefreshCookieFactoryTest,RedisFailureTest,ClientIpResolverTest'
```

결과: **46 실행, 실패 0, 오류 0, 건너뜀 0** (34 + 2 + 5 + 5). 셸의 기본 `JAVA_HOME`(JDK 8)으로 한 첫 실행은 Maven 단계에서 실패해 JDK 25로 다시 실행했다.

| 관심 항목 | 테스트 |
| --- | --- |
| 쿠키 속성·삭제 | `RefreshCookieFactoryTest.issue_attributes`, `clear_sameScope`; `AuthIntegrationTest.login_success` |
| 재발급 | `AuthIntegrationTest.refresh_rotates`, `refresh_reuse_killsOnlyThatSession`, `refresh_concurrent_oneWins`, `refresh_unauthorized_cases`, `refresh_inactiveOrVersionMismatch`, `refresh_503Split` |
| Origin·CORS | `credentialedRequests_originContentTypeBody`, `cors_preflightAndExposedHeaders`, `logout_withoutCookie_allowsMissingOrigin` (`AuthIntegrationTest`) |
| 로그아웃 | `logout_currentDeviceOnly`, `logout_byRefreshOnly_andExpiredAccess`, `logout_expiredAccessAlone_cannotRevoke`, `logout_collision`, `logout_verifiesPresentedHash`, `logout_inactiveMember_notUsable`, `logout_redisUncertain_is503`, `logout_revokesEvenIfRefreshRotatesBeforeRevoke` (`AuthIntegrationTest`) |
| 프록시 IP | `ClientIpResolverTest` |

테스트는 `test` 프로필(`Secure=false`, 예시 origin)과 MockMvc 기반 확인이며, 브라우저의 쿠키 저장·전송이나 TLS를 증명하지 않는다.

## 7. 실환경 검증과 SCRUM-76 인계 (이번 검토에서는 NOT PERFORMED)

[SCRUM-76](https://rhrudals312.atlassian.net/browse/SCRUM-76) `[W38-B] FE·BE 통합 주소·쿠키·콜백 실환경 확인`: 담당 고경민, **진행 중**(2026-12-02 조회), 상위 SCRUM-52.

- Jira에 기록된 2026-12-01 사전 검증(이번 검토에서 재현하지 않음): BE `34025cf` `prod` 프로필, localhost HTTPS·자체 CA·Node 클라이언트에서 preflight 허용/거부, 로그인·재발급 쿠키 속성, 로그아웃 삭제 쿠키·세션 폐기 확인.
- 같은 기록의 미검증: 브라우저의 `Secure` 쿠키 저장·전송·삭제, FE UI·브라우저 CORS, 공인 인증서·실제 도메인·Vercel·Preview, OAuth 콜백.

남은 확인(D26·D28 호스트·정책 확정 후). 선행 조건: 도메인(`agrimate.site` 구매는 확인됐으나 DNS 관리·인증서·FE/API 호스트 배정 미확인), 스테이징 FE·API HTTPS URL, 테스트 계정, env 파일을 확인할 권한자. OAuth는 구현과 제공자 앱·콜백 URL 등록이 추가로 필요하다.

- [ ] 활성 프로필이 `prod`이고 `APP_AUTH_COOKIE_SECURE` override가 없음
- [ ] `CORS_ALLOWED_ORIGINS`가 실제 FE origin과 정확히 일치, 다른 origin의 preflight·재발급은 403
- [ ] 로그인 `Set-Cookie`에 `Secure; HttpOnly; SameSite=Lax; Path=/api/v1/auth`
- [ ] Chrome·Safari에서 새로고침 후 재발급, 회전, 로그아웃 후 쿠키 삭제와 재발급 401
- [ ] 프록시 뒤 클라이언트 IP별 요청 제한
- [ ] (구현 후) Google·Naver 콜백의 성공·취소·실패·state 불일치
