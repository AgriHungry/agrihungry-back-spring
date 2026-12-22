package com.agrihungry.auth.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * 테스트 전용 일회용 자체 서명 인증서. JDK의 keytool로 임시 디렉터리에 만들고(유효 1일) 저장소 밖에 남기지 않는다. 키 저장소 비밀번호는 실행마다 난수다.
 */
public final class TestCertificate {

    private final SSLContext server;
    private final SSLContext client;

    private TestCertificate(SSLContext server, SSLContext client) {
        this.server = server;
        this.client = client;
    }

    /** @param subjectAltName keytool SAN 표기(예: {@code ip:127.0.0.1}, {@code dns:other.invalid}) */
    public static TestCertificate create(Path directory, String subjectAltName) {
        try {
            char[] password = UUID.randomUUID().toString().toCharArray();
            Path store = directory.resolve("smtp-" + UUID.randomUUID() + ".p12");
            String keytool = Path.of(
                            System.getProperty("java.home"),
                            "bin",
                            System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool")
                    .toString();
            Process process = new ProcessBuilder(List.of(
                            keytool,
                            "-genkeypair",
                            "-alias",
                            "smtp",
                            "-keyalg",
                            "EC",
                            "-groupname",
                            "secp256r1",
                            "-dname",
                            "CN=receiver.test",
                            "-ext",
                            "SAN=" + subjectAltName,
                            "-validity",
                            "1",
                            "-storetype",
                            "PKCS12",
                            "-keystore",
                            store.toString(),
                            "-storepass",
                            new String(password),
                            "-keypass",
                            new String(password)))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                throw new IllegalStateException("keytool failed");
            }
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(store)) {
                keys.load(in, password);
            }
            Files.deleteIfExists(store);

            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(keys, password);
            SSLContext server = SSLContext.getInstance("TLS");
            server.init(keyManagers.getKeyManagers(), null, null);

            KeyStore trusted = KeyStore.getInstance("PKCS12");
            trusted.load(null, null);
            trusted.setCertificateEntry("smtp", keys.getCertificate("smtp"));
            TrustManagerFactory trustManagers =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trusted);
            SSLContext client = SSLContext.getInstance("TLS");
            client.init(null, trustManagers.getTrustManagers(), null);
            return new TestCertificate(server, client);
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public SSLContext serverContext() {
        return server;
    }

    /** 이 인증서만 신뢰하는 클라이언트 소켓 팩터리. 서버 이름 확인은 하지 않으므로 호출자(Jakarta Mail)가 켜야 한다. */
    public SSLSocketFactory clientSocketFactory() {
        return client.getSocketFactory();
    }
}
