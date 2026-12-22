package com.agrihungry.auth.acceptance;

import com.agrihungry.auth.support.CapturingPasswordResetMailer;
import com.agrihungry.auth.support.FakeOidcProvider;
import com.nimbusds.jwt.JWTClaimsSet;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import tools.jackson.databind.ObjectMapper;

/**
 * 시연 서버의 loopback 전용 보조 HTTP(테스트 코드). 두 가지 일을 한다.
 *
 * <ul>
 *   <li><b>가짜 제공자의 인가 화면</b>({@code /authorize}·{@code /decide}): {@link FakeOidcProvider}에는 브라우저가 열 화면이 없어 여기서 더한다. 고른 값으로 다음
 *       token·userinfo 응답을 {@link FakeOidcProvider}에 정해 두고 BE 콜백으로 돌려보낸다. 응답이 하나뿐이라 <b>한 번에 한 흐름</b>만 진행한다.
 *   <li><b>진단</b>({@code /mail}·{@code /clock}·{@code /db}·{@code /shutdown}): 메모리에만 있는 메일 코드를 읽고, 서버 시계를 앞당기고, 행 상태를 센다.
 *   <li><b>가짜 폐기 제어</b>({@code GET /revocation}·{@code POST /revocation/run}, SCRUM-27): 폐기 켬일 때만 loopback 가짜 폐기 endpoint를 부르는 작업자를
 *       한 번 돌린다. 상태는 켬 여부·받은 요청 수·경로만 내며 token·form·암호문·subject는 내지 않는다.
 * </ul>
 */
final class DemoIdentityProvider implements AutoCloseable {

    static final String ISSUER = "https://issuer.example.test";
    static final String GOOGLE_CLIENT_ID = "fake-google-client";
    static final String NAVER_CLIENT_ID = "fake-naver-client";
    /** 수동 실행 한 번의 행 상한. 운영 기본 {@code max-batch}와 같다. */
    static final int MANUAL_RUN_BATCH = 20;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final FakeOidcProvider tokens;
    private final OffsetClock clock;
    private final String redirectPrefix;
    private final Map<String, CapturingPasswordResetMailer.Mail> lastMail = new LinkedHashMap<>();
    private final Map<String, Integer> mailCounts = new LinkedHashMap<>();

    private volatile Function<String, CapturingPasswordResetMailer.Mail> mail = kind -> null;
    private volatile Supplier<Object> rows = Map::of;
    private volatile Runnable shutdown = () -> {};
    /** 폐기 끔이면 {@code null}: 실행 요청은 호출 없이 고정 응답이다. */
    private volatile IntSupplier revocationRun;

    private volatile Supplier<List<String>> revocationPaths = List::of;
    private volatile String lastAccessToken;

    DemoIdentityProvider(FakeOidcProvider tokens, OffsetClock clock, String feOrigin, int port) {
        this.tokens = tokens;
        this.clock = clock;
        this.redirectPrefix = feOrigin + "/api/v1/auth/oauth2/";
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/authorize", this::authorize);
        server.createContext("/decide", this::decide);
        server.createContext("/mail", this::mail);
        server.createContext("/clock", this::clock);
        server.createContext("/db", exchange -> json(exchange, 200, rows.get()));
        server.createContext("/shutdown", this::shutdown);
        server.createContext("/revocation", this::revocation);
        server.createContext("/revocation/run", this::runRevocation);
        server.start();
    }

    URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    /** 앱이 뜬 뒤에 연결한다. {@code mail}은 종류({@code signup|withdrawal|reset})의 새 메일 한 통(없으면 {@code null}). */
    void connect(Function<String, CapturingPasswordResetMailer.Mail> mail, Supplier<Object> rows, Runnable shutdown) {
        this.mail = mail;
        this.rows = rows;
        this.shutdown = shutdown;
    }

    /** 폐기 켬일 때만 앱이 뜬 뒤 연결한다. {@code runDue}는 가짜 endpoint 작업자의 한 번 실행(가져간 행 수), {@code requestPaths}는 받은 폐기 요청의 경로. */
    void connectRevocation(IntSupplier runDue, Supplier<List<String>> requestPaths) {
        this.revocationPaths = requestPaths;
        this.revocationRun = runDue;
    }

    /** 마지막 가짜 인가가 정한 access token. 테스트가 폐기 요청 값을 대조할 때만 쓰며 HTTP로는 내지 않는다. */
    String lastAccessToken() {
        return lastAccessToken;
    }

    private void authorize(HttpExchange exchange) throws IOException {
        Map<String, String> query = query(exchange);
        String redirectUri = query.getOrDefault("redirect_uri", "");
        if (!redirectUri.startsWith(redirectPrefix)) {
            html(exchange, 400, "<p>unexpected redirect_uri</p>");
            return;
        }
        boolean naver = NAVER_CLIENT_ID.equals(query.get("client_id"));
        StringBuilder body = new StringBuilder("<!doctype html><html lang=\"ko\"><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>FAKE provider</title><body><h1>가짜 ")
                .append(naver ? "네이버" : "Google")
                .append(" 인가 화면 (로컬 시험용)</h1><p id=\"purpose\">")
                .append(redirectUri.endsWith("/reauth/callback") ? "reauth" : "login")
                .append("</p><p id=\"params\">")
                .append(escape(String.join(" ", query.keySet())))
                .append(query.containsKey("max_age") ? " max_age=" + escape(query.get("max_age")) : "")
                .append(query.containsKey("auth_type") ? " auth_type=" + escape(query.get("auth_type")) : "")
                .append("</p><form action=\"/decide\" method=\"get\">");
        for (String name : List.of("redirect_uri", "state", "nonce", "client_id")) {
            body.append("<input type=\"hidden\" name=\"")
                    .append(name)
                    .append("\" value=\"")
                    .append(escape(query.getOrDefault(name, "")))
                    .append("\">");
        }
        body.append("<input type=\"hidden\" name=\"shown_at\" value=\"")
                .append(clock.instant().getEpochSecond())
                .append("\">")
                .append("<p><label>계정 식별자 <input name=\"sub\" value=\"demo-sub-1\" required></label></p>")
                .append("<p><label>이메일(비우면 없음) <input name=\"email\" value=\"demo1@example.test\"></label></p>")
                .append("<p><label>이메일 검증 <select name=\"verified\">")
                .append("<option value=\"true\">검증됨</option><option value=\"false\">미검증</option></select></label></p>")
                .append("<p><label>auth_time <select name=\"auth_time\">")
                .append("<option value=\"fresh\">방금 로그인</option><option value=\"stale\">1시간 전</option>")
                .append("<option value=\"none\">없음</option></select></label></p>")
                .append("<p><button name=\"action\" value=\"approve\">계속</button> ")
                .append("<button name=\"action\" value=\"cancel\">취소</button></p></form></body></html>");
        html(exchange, 200, body.toString());
    }

    private void decide(HttpExchange exchange) throws IOException {
        Map<String, String> query = query(exchange);
        String redirectUri = query.getOrDefault("redirect_uri", "");
        if (!redirectUri.startsWith(redirectPrefix)) {
            html(exchange, 400, "<p>unexpected redirect_uri</p>");
            return;
        }
        String state = encode(query.getOrDefault("state", ""));
        if (!"approve".equals(query.get("action"))) {
            redirect(exchange, redirectUri + "?error=access_denied&state=" + state);
            return;
        }
        String authTime = query.getOrDefault("auth_time", "fresh");
        if ("fresh".equals(authTime)) {
            // BE는 auth_time이 M-15의 초보다 엄격히 커야 새 로그인으로 본다. 화면을 연 초가 지난 뒤에 발급한다.
            passSecond(Long.parseLong(query.getOrDefault("shown_at", "0")));
        }
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(query.get("client_id"))
                .subject(query.get("sub"))
                .issueTime(Date.from(clock.instant()))
                .expirationTime(Date.from(clock.instant().plus(Duration.ofMinutes(5))))
                .claim("nonce", query.get("nonce"));
        String email = query.getOrDefault("email", "").strip();
        boolean verified = "true".equals(query.get("verified"));
        if (!email.isEmpty()) {
            claims.claim("email", email).claim("email_verified", verified);
        }
        if ("fresh".equals(authTime)) {
            claims.claim("auth_time", clock.instant().getEpochSecond());
        } else if ("stale".equals(authTime)) {
            claims.claim("auth_time", clock.instant().getEpochSecond() - 3600);
        }
        String accessToken = "fake-access-" + UUID.randomUUID();
        lastAccessToken = accessToken;
        tokens.respondIdToken(tokens.sign(claims.build()), accessToken);
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", query.get("sub"));
        if (!email.isEmpty()) {
            profile.put("email", email);
        }
        tokens.respondUserInfo(Map.of("resultcode", "00", "message", "success", "response", profile));
        redirect(exchange, redirectUri + "?code=fake-code-" + UUID.randomUUID() + "&state=" + state);
    }

    private void passSecond(long second) {
        while (clock.instant().getEpochSecond() <= second) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** {@code GET /mail?kind=signup|withdrawal|reset}: 지금까지 받은 수와 마지막 한 통. */
    private synchronized void mail(HttpExchange exchange) throws IOException {
        String kind = query(exchange).getOrDefault("kind", "");
        if (!List.of("signup", "withdrawal", "reset").contains(kind)) {
            json(exchange, 400, Map.of("error", "kind=signup|withdrawal|reset"));
            return;
        }
        for (CapturingPasswordResetMailer.Mail next = mail.apply(kind); next != null; next = mail.apply(kind)) {
            lastMail.put(kind, next);
            mailCounts.merge(kind, 1, Integer::sum);
        }
        CapturingPasswordResetMailer.Mail last = lastMail.get(kind);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", mailCounts.getOrDefault(kind, 0));
        if (last != null) {
            body.put("email", last.email());
            body.put("code", last.code());
        }
        json(exchange, 200, body);
    }

    /** {@code GET}은 현재 offset, {@code POST ?advanceSeconds=n}은 앞당기기, {@code POST ?reset=true}는 원래대로. */
    private void clock(HttpExchange exchange) throws IOException {
        if ("POST".equals(exchange.getRequestMethod())) {
            Map<String, String> query = query(exchange);
            if ("true".equals(query.get("reset"))) {
                clock.reset();
            } else {
                clock.advance(Duration.ofSeconds(Long.parseLong(query.getOrDefault("advanceSeconds", "0"))));
            }
        }
        json(exchange, 200, Map.of("offsetSeconds", clock.offset().toSeconds()));
    }

    private void shutdown(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            json(exchange, 405, Map.of("error", "POST"));
            return;
        }
        json(exchange, 200, Map.of("stopping", true));
        new Thread(shutdown, "oauth-demo-shutdown").start();
    }

    /** {@code GET /revocation}: 켬 여부, 가짜 endpoint가 받은 요청 수와 경로만. */
    private void revocation(HttpExchange exchange) throws IOException {
        if (!"/revocation".equals(exchange.getRequestURI().getPath())) {
            json(exchange, 404, Map.of("error", "not found"));
            return;
        }
        if (!"GET".equals(exchange.getRequestMethod())) {
            json(exchange, 405, Map.of("error", "GET"));
            return;
        }
        List<String> paths = List.copyOf(revocationPaths.get());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enabled", revocationRun != null);
        body.put("requestCount", paths.size());
        body.put("paths", paths);
        json(exchange, 200, body);
    }

    /** {@code POST /revocation/run}: 기한이 된 행을 최대 {@value #MANUAL_RUN_BATCH}개 처리한다. 끔이면 호출 없이 503. */
    private void runRevocation(HttpExchange exchange) throws IOException {
        if (!"/revocation/run".equals(exchange.getRequestURI().getPath())) {
            json(exchange, 404, Map.of("error", "not found"));
            return;
        }
        if (!"POST".equals(exchange.getRequestMethod())) {
            json(exchange, 405, Map.of("error", "POST"));
            return;
        }
        IntSupplier run = revocationRun;
        if (run == null) {
            json(exchange, 503, Map.of("error", "revocation unavailable"));
            return;
        }
        int claimed;
        try {
            claimed = run.getAsInt();
        } catch (RuntimeException e) {
            // 원인 메시지에는 값이 섞일 수 있어 종류만 낸다.
            json(exchange, 500, Map.of("error", e.getClass().getSimpleName()));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("claimed", claimed);
        body.put("requestCount", revocationPaths.get().size());
        json(exchange, 200, body);
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> values = new LinkedHashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) {
            return values;
        }
        for (String pair : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(
                    URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
        }
        return values;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void html(HttpExchange exchange, int status, String body) throws IOException {
        send(exchange, status, "text/html; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void json(HttpExchange exchange, int status, Object body) throws IOException {
        send(exchange, status, "application/json", JSON.writeValueAsBytes(body));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    Clock clock() {
        return clock;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
