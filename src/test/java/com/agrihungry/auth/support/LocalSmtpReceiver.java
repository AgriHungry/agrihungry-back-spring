package com.agrihungry.auth.support;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLSocket;

/**
 * 테스트 전용 SMTP 수신기. 루프백 임의 포트에서만 듣고, 받은 메시지를 메모리에만 담으며 어디로도 전달하지 않는다. STARTTLS·암묵적 TLS·AUTH PLAIN을 지원하고
 * 단계별 거절·연결 끊기·무응답을 흉내 낸다. 주고받은 단계는 {@link #events()}로 확인한다(예: TLS 이전 AUTH가 있었는지).
 */
public final class LocalSmtpReceiver implements AutoCloseable {

    public enum Mode {
        /** STARTTLS를 광고한다. */
        STARTTLS,
        /** 연결부터 TLS. */
        IMPLICIT_TLS,
        /** STARTTLS 없이 평문으로 AUTH PLAIN을 광고한다(다운그레이드 흉내). */
        PLAINTEXT_ONLY
    }

    public enum Fault {
        NONE,
        /** 연결은 받지만 인사말을 보내지 않는다. */
        SILENT_GREETING,
        /** MAIL FROM에 451. */
        REJECT_MAIL,
        /** RCPT TO에 550. */
        REJECT_RCPT,
        /** 본문을 다 받은 뒤 554. */
        REJECT_DATA,
        /** 본문을 다 받은 뒤 응답 없이 연결을 끊는다. */
        DROP_AFTER_DATA,
        /** 본문을 다 받은 뒤 응답하지 않는다. */
        STALL_AFTER_DATA,
        /** TLS 뒤 EHLO에 AUTH를 광고하지 않고, 인증 없는 MAIL도 받는다(개방형 릴레이 흉내). */
        NO_AUTH_ADVERTISED,
        /** TLS 뒤 EHLO에 클라이언트가 쓸 수 없는 인증 방식만 광고하고, 인증 없는 MAIL도 받는다. */
        UNUSABLE_AUTH_MECHANISM
    }

    /** 받은 메시지. {@code data}는 점 채우기를 푼 원문이다. */
    public record Received(String envelopeFrom, List<String> recipients, String data, String authUser) {}

    private final ServerSocket server;
    private final Mode mode;
    private final TestCertificate certificate;
    private final String username;
    private final String password;
    private final BlockingQueue<Received> received = new LinkedBlockingQueue<>();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final AtomicInteger connections = new AtomicInteger();
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Fault fault = Fault.NONE;

    public LocalSmtpReceiver(Mode mode, TestCertificate certificate, String username, String password)
            throws IOException {
        this.mode = mode;
        this.certificate = certificate;
        this.username = username;
        this.password = password;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().name("local-smtp-accept").start(this::accept);
    }

    public String host() {
        return server.getInetAddress().getHostAddress();
    }

    public int port() {
        return server.getLocalPort();
    }

    public void fault(Fault next) {
        fault = next;
    }

    public void reset() {
        fault = Fault.NONE;
        received.clear();
        events.clear();
        connections.set(0);
    }

    public List<String> events() {
        return List.copyOf(events);
    }

    public int connections() {
        return connections.get();
    }

    /** 본문까지 받은 메시지를 기다린다. 시간 안에 없으면 {@code null}. */
    public Received await(long millis) {
        try {
            return received.poll(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws IOException {
        closed.countDown();
        server.close();
        for (Socket socket : sockets) {
            closeQuietly(socket);
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                connections.incrementAndGet();
                sockets.add(socket);
                Thread.ofPlatform().daemon().name("local-smtp-session").start(() -> session(socket));
            } catch (IOException e) {
                // 닫는 중이다.
            }
        }
    }

    private void session(Socket raw) {
        Socket socket = raw;
        try {
            raw.setSoTimeout(30_000);
            boolean tls = false;
            if (mode == Mode.IMPLICIT_TLS) {
                socket = upgrade(raw);
                tls = true;
            }
            if (fault == Fault.SILENT_GREETING) {
                closed.await(30, TimeUnit.SECONDS);
                return;
            }
            Line line = new Line(socket);
            line.reply("220 receiver.test ESMTP");
            String from = null;
            List<String> recipients = new ArrayList<>();
            String authUser = null;
            for (String command = line.read(); command != null; command = line.read()) {
                String upper = command.toUpperCase(Locale.ROOT);
                if (upper.startsWith("EHLO") || upper.startsWith("HELO")) {
                    List<String> extensions = new ArrayList<>(List.of("receiver.test"));
                    if (!tls && mode == Mode.STARTTLS) {
                        extensions.add("STARTTLS");
                    }
                    if (!tls || fault != Fault.NO_AUTH_ADVERTISED) {
                        extensions.add(
                                tls && fault == Fault.UNUSABLE_AUTH_MECHANISM ? "AUTH X-UNSUPPORTED" : "AUTH PLAIN");
                    }
                    for (int i = 0; i < extensions.size(); i++) {
                        line.reply("250" + (i == extensions.size() - 1 ? " " : "-") + extensions.get(i));
                    }
                } else if (upper.equals("STARTTLS")) {
                    if (tls || mode != Mode.STARTTLS) {
                        line.reply("502 not supported");
                        continue;
                    }
                    line.reply("220 ready");
                    events.add("STARTTLS");
                    try {
                        socket = upgrade(socket);
                    } catch (IOException e) {
                        events.add("TLS-FAILED");
                        return;
                    }
                    tls = true;
                    events.add("TLS");
                    line = new Line(socket);
                } else if (upper.startsWith("AUTH PLAIN")) {
                    events.add(tls ? "AUTH" : "AUTH-PLAINTEXT");
                    String payload = command.length() > "AUTH PLAIN".length()
                            ? command.substring("AUTH PLAIN".length()).trim()
                            : "";
                    if (payload.isEmpty()) {
                        line.reply("334 ");
                        payload = line.read();
                    }
                    String[] parts =
                            new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8).split("\0", -1);
                    if (parts.length == 3 && parts[1].equals(username) && parts[2].equals(password)) {
                        authUser = parts[1];
                        line.reply("235 ok");
                    } else {
                        events.add("AUTH-REJECTED");
                        line.reply("535 authentication failed");
                    }
                } else if (upper.startsWith("MAIL FROM:")) {
                    events.add("MAIL");
                    if (authUser == null
                            && fault != Fault.NO_AUTH_ADVERTISED
                            && fault != Fault.UNUSABLE_AUTH_MECHANISM) {
                        line.reply("530 authentication required");
                    } else if (fault == Fault.REJECT_MAIL) {
                        line.reply("451 try later");
                    } else {
                        from = address(command);
                        line.reply("250 ok");
                    }
                } else if (upper.startsWith("RCPT TO:")) {
                    events.add("RCPT");
                    if (fault == Fault.REJECT_RCPT) {
                        line.reply("550 no such user");
                    } else {
                        recipients.add(address(command));
                        line.reply("250 ok");
                    }
                } else if (upper.equals("DATA")) {
                    if (from == null || recipients.isEmpty()) {
                        line.reply("503 bad sequence");
                        continue;
                    }
                    line.reply("354 go ahead");
                    StringBuilder data = new StringBuilder();
                    for (String body = line.read(); body != null && !body.equals("."); body = line.read()) {
                        data.append(body.startsWith("..") ? body.substring(1) : body)
                                .append("\r\n");
                    }
                    events.add("DATA");
                    received.add(new Received(from, List.copyOf(recipients), data.toString(), authUser));
                    switch (fault) {
                        case REJECT_DATA -> line.reply("554 rejected");
                        case DROP_AFTER_DATA -> {
                            return;
                        }
                        case STALL_AFTER_DATA -> {
                            closed.await(30, TimeUnit.SECONDS);
                            return;
                        }
                        default -> line.reply("250 queued");
                    }
                    from = null;
                    recipients.clear();
                } else if (upper.equals("RSET")) {
                    from = null;
                    recipients.clear();
                    line.reply("250 ok");
                } else if (upper.equals("NOOP")) {
                    line.reply("250 ok");
                } else if (upper.equals("QUIT")) {
                    events.add("QUIT");
                    line.reply("221 bye");
                    return;
                } else {
                    line.reply("500 unknown");
                }
            }
        } catch (IOException e) {
            // 상대가 끊었거나 TLS 협상이 실패했다.
            if (mode == Mode.IMPLICIT_TLS && socket == raw) {
                events.add("TLS-FAILED");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeQuietly(socket);
            closeQuietly(raw);
            sockets.remove(raw);
        }
    }

    private Socket upgrade(Socket socket) throws IOException {
        SSLSocket tls = (SSLSocket) certificate
                .serverContext()
                .getSocketFactory()
                .createSocket(socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true);
        tls.setUseClientMode(false);
        tls.startHandshake();
        return tls;
    }

    private static String address(String command) {
        int start = command.indexOf('<');
        int end = command.indexOf('>');
        return start >= 0 && end > start ? command.substring(start + 1, end) : "";
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            // 이미 닫혔다.
        }
    }

    private static final class Line {
        private final BufferedReader in;
        private final OutputStream out;

        private Line(Socket socket) throws IOException {
            this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            this.out = socket.getOutputStream();
        }

        private String read() throws IOException {
            return in.readLine();
        }

        private void reply(String text) throws IOException {
            out.write((text + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }
    }
}
