# AgriHungry BE 운영 이미지 (SCRUM-52). 로컬 개발은 이 파일을 쓰지 않는다(README의 mvnw·docker compose).
# 빌드: docker build -t agrihungry-be:local .      실행·환경 변수·포트: docs/deployment/SCRUM-52-deployment-preparation.md
# 이미지에는 비밀 값을 넣지 않는다. 모든 비밀·환경별 값은 실행 시 환경 변수(--env-file)로만 주입한다. (41-6)

# ---- 1단계: 빌드 (JDK 25, 저장소의 Maven Wrapper 사용) ----
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

# 의존성 계층을 소스 변경과 분리해 캐시한다. pom.xml이 바뀔 때만 다시 받는다.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY src/ src/
# 테스트·Spotless는 CI(ci.yml의 ./mvnw -B verify)가 맡는다. 이미지 빌드는 패키징만 한다.
RUN ./mvnw -B -q -DskipTests package \
    && java -Djarmode=tools -jar target/agrihungry-*.jar extract --layers --launcher --destination /workspace/extracted

# ---- 2단계: 실행 (JRE 25, 비루트) ----
FROM eclipse-temurin:25-jre
WORKDIR /app

RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app

# 자주 바뀌는 계층을 마지막에 둔다.
COPY --from=build --chown=app:app /workspace/extracted/dependencies/ ./
COPY --from=build --chown=app:app /workspace/extracted/spring-boot-loader/ ./
COPY --from=build --chown=app:app /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=app:app /workspace/extracted/application/ ./

# prod 프로필을 기본으로 한다. 프로필을 빠뜨리면 local로 떠서 쿠키 Secure가 꺼지는 위험(SCRUM-75 검토 4-1)을 막는다.
# 비밀이 아닌 기본값만 둔다. JWT_SECRET·DB_URL·DB_USERNAME·DB_PASSWORD는 폴백이 없어 없으면 기동 실패다. 반면 CORS_ALLOWED_ORIGINS(→localhost:5173),
# REDIS_HOST(→localhost), REDIS_PASSWORD(→빈 값), AUTH_TRUSTED_PROXIES(→빈 값)는 application.yml 폴백이 있어 빠뜨려도 조용히 기동한다. 가이드 5절의 표를 본다.
# SERVER_FORWARD_HEADERS_STRATEGY=none: 서블릿 컨테이너가 X-Forwarded-*로 remoteAddr를 바꾸지 않게 고정한다. 클라이언트 IP 해석은 앱의
# ClientIpResolver(AUTH_TRUSTED_PROXIES)만 맡는다. 이 값이 켜지면(예: native) Tomcat의 기본 내부 프록시 범위(사설 대역)가 신뢰돼 위조가 가능해진다.
ENV SPRING_PROFILES_ACTIVE=prod \
    SERVER_PORT=8080 \
    SERVER_FORWARD_HEADERS_STRATEGY=none \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

USER app
EXPOSE 8080

# 시작 명령 검증(2026-12-02): `extract --layers --launcher`가 만든 4개 계층(dependencies, spring-boot-loader, snapshot-dependencies, application)을
# 이 순서로 한 디렉터리에 합친 뒤 `java org.springframework.boot.loader.launch.JarLauncher`를 작업 디렉터리에서 실행하면(기본 클래스패스 ".")
# Start-Class를 찾아 앱이 시작되고 prod 프로필이 활성화됨을 로컬(Windows, JDK 25.0.5.1, Spring Boot 4.2.0)에서 확인했다. docker build·Linux 이미지에서의 실행은 미검증이다.
# exec로 java를 PID 1로 두어 docker stop(SIGTERM)이 Spring의 정상 종료로 전달되게 한다.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
