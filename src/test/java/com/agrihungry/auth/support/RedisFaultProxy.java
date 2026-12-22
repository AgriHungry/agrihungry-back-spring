package com.agrihungry.auth.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 테스트 전용 TCP 중계. 앱과 Redis 사이에서 장애를 만든다: 전체 정지({@link #stall}), 중단({@link #down}), 특정 명령의 요청 보류·응답 보류·지연, 실행된 명령의 응답을
 * 버리고 연결 끊기. 명령은 요청 바이트에 들어 있는 표식 문자열로 고른다. 응답이 중계에 도착했다면 Redis는 그 명령을 이미 실행한 것이다.
 */
public final class RedisFaultProxy implements AutoCloseable {

    private enum Kind {
        HOLD_REQUEST,
        HOLD_REPLY,
        DROP_REPLY_AND_DISCONNECT,
        DOWN_BEFORE_REQUEST
    }

    /** 한 번만 발동하는 장애. */
    public static final class Fault {
        private final Kind kind;
        private final String marker;
        private final CountDownLatch triggered = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final CountDownLatch replied = new CountDownLatch(1);
        private volatile Duration holdFor;
        private volatile String reply;

        private Fault(Kind kind, String marker) {
            this.kind = kind;
            this.marker = marker;
        }

        /** 보류한 요청·응답을 통과시킨다. */
        public void release() {
            released.countDown();
        }

        public boolean wasTriggered() {
            return triggered.getCount() == 0;
        }

        /** Redis가 이 명령에 돌려준 응답 원문. 시간 안에 오지 않으면 실패한다. */
        public String awaitReply() throws InterruptedException {
            if (!replied.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Redis reply not observed for marker " + marker);
            }
            return reply;
        }

        private void awaitRelease() throws InterruptedException {
            if (holdFor == null) {
                released.await(2, TimeUnit.MINUTES);
            } else {
                released.await(holdFor.toMillis(), TimeUnit.MILLISECONDS);
            }
        }
    }

    private final ServerSocket server;
    private final String upstreamHost;
    private final int upstreamPort;
    private final Set<Link> links = ConcurrentHashMap.newKeySet();
    private final List<Fault> faults = new CopyOnWriteArrayList<>();
    private volatile boolean down;
    private volatile CountDownLatch stall = new CountDownLatch(0);

    public RedisFaultProxy(String upstreamHost, int upstreamPort) throws IOException {
        this.upstreamHost = upstreamHost;
        this.upstreamPort = upstreamPort;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        start("redis-proxy-accept", this::accept);
    }

    public String host() {
        return server.getInetAddress().getHostAddress();
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Redis가 응답하지 않는 상태: 연결은 살아 있고 어떤 바이트도 지나가지 않는다. */
    public void stall() {
        stall = new CountDownLatch(1);
    }

    /** Redis가 내려간 상태: 기존 연결을 끊고 새 연결도 바로 닫는다. */
    public void down() {
        down = true;
        links.forEach(Link::close);
    }

    /** 모든 장애를 걷는다. */
    public void restore() {
        down = false;
        stall.countDown();
        faults.forEach(Fault::release);
        faults.clear();
    }

    /** 요청을 Redis에 늦게 전달한다({@link Fault#release}까지). */
    public Fault holdRequest(String marker) {
        return arm(new Fault(Kind.HOLD_REQUEST, marker));
    }

    /** Redis는 실행하지만 응답을 앱에 보내지 않는다({@link Fault#release}까지). */
    public Fault holdReply(String marker) {
        return arm(new Fault(Kind.HOLD_REPLY, marker));
    }

    /** 응답을 {@code delay}만큼 늦게 보낸다. */
    public Fault delayReply(String marker, Duration delay) {
        Fault fault = new Fault(Kind.HOLD_REPLY, marker);
        fault.holdFor = delay;
        return arm(fault);
    }

    /** Redis가 실행한 뒤 응답을 버리고 그 연결을 끊는다. 새 연결은 받는다. */
    public Fault dropReplyAndDisconnect(String marker) {
        return arm(new Fault(Kind.DROP_REPLY_AND_DISCONNECT, marker));
    }

    /** 요청을 Redis에 전달하지 않고 {@link #down}이 된다. */
    public Fault downBeforeRequest(String marker) {
        return arm(new Fault(Kind.DOWN_BEFORE_REQUEST, marker));
    }

    private Fault arm(Fault fault) {
        faults.add(fault);
        return fault;
    }

    @Override
    public void close() throws IOException {
        restore();
        server.close();
        links.forEach(Link::close);
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                if (down) {
                    client.close();
                    continue;
                }
                Link link = new Link(client, new Socket(upstreamHost, upstreamPort));
                links.add(link);
                start("redis-proxy-request", link::requests);
                start("redis-proxy-reply", link::replies);
            } catch (IOException e) {
                // 닫는 중이거나 상대가 먼저 끊었다.
            }
        }
    }

    private static void start(String name, Runnable task) {
        Thread.ofPlatform().daemon().name(name).start(task);
    }

    private final class Link {
        private final Socket client;
        private final Socket upstream;
        private volatile Fault onReply;

        private Link(Socket client, Socket upstream) {
            this.client = client;
            this.upstream = upstream;
        }

        private void requests() {
            pump(client, upstream, (chunk, out) -> {
                stall.await();
                Fault fault = match(chunk);
                if (fault != null) {
                    fault.triggered.countDown();
                    switch (fault.kind) {
                        case HOLD_REQUEST -> {
                            fault.awaitRelease();
                            onReply = fault;
                        }
                        case HOLD_REPLY, DROP_REPLY_AND_DISCONNECT -> onReply = fault;
                        case DOWN_BEFORE_REQUEST -> {
                            down();
                            return;
                        }
                    }
                }
                out.write(chunk);
                out.flush();
            });
        }

        private void replies() {
            pump(upstream, client, (chunk, out) -> {
                Fault fault = onReply;
                if (fault != null) {
                    onReply = null;
                    fault.reply = new String(chunk, StandardCharsets.UTF_8);
                    fault.replied.countDown();
                    if (fault.kind == Kind.DROP_REPLY_AND_DISCONNECT) {
                        close();
                        return;
                    }
                    if (fault.kind == Kind.HOLD_REPLY) {
                        fault.awaitRelease();
                    }
                }
                stall.await();
                out.write(chunk);
                out.flush();
            });
        }

        private Fault match(byte[] chunk) {
            String text = new String(chunk, StandardCharsets.UTF_8);
            for (Fault fault : faults) {
                if (!fault.wasTriggered() && text.contains(fault.marker)) {
                    return fault;
                }
            }
            return null;
        }

        private void pump(Socket from, Socket to, Forwarder forwarder) {
            byte[] buffer = new byte[65536];
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                    forwarder.forward(Arrays.copyOf(buffer, read), out);
                }
            } catch (IOException e) {
                // 연결이 끊겼다.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                close();
            }
        }

        private void close() {
            links.remove(this);
            try {
                client.close();
            } catch (IOException e) {
                // 이미 닫혔다.
            }
            try {
                upstream.close();
            } catch (IOException e) {
                // 이미 닫혔다.
            }
        }
    }

    private interface Forwarder {
        void forward(byte[] chunk, OutputStream out) throws IOException, InterruptedException;
    }
}
