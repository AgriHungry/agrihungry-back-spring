package com.agrihungry.auth.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agrihungry.TestcontainersConfiguration;
import com.agrihungry.auth.mail.PasswordResetMailProperties.Security;
import com.agrihungry.auth.support.LocalSmtpReceiver;
import com.agrihungry.auth.support.LocalSmtpReceiver.Fault;
import com.agrihungry.auth.support.LocalSmtpReceiver.Mode;
import com.agrihungry.auth.support.LocalSmtpReceiver.Received;
import com.agrihungry.auth.support.TestCertificate;
import com.jayway.jsonpath.JsonPath;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * A-10~A-12를 실제 SMTP 어댑터로 끝까지 검증한다. 메일은 이 테스트가 띄운 루프백 수신기(STARTTLS·자체 서명 인증서·합성 자격 증명)에만 가고 외부로 나가지 않는다.
 * 코드는 수신기가 받은 메일 본문에서 읽는다. MySQL·Redis는 Testcontainers 일회용 컨테이너다.
 */
@Testcontainers(disabledWithoutDocker = true)
@Import({TestcontainersConfiguration.class, SmtpPasswordResetIntegrationTest.LocalSmtpConfig.class})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
class SmtpPasswordResetIntegrationTest {

    private static final String EMAIL = "smtp-reset-" + UUID.randomUUID() + "@example.invalid";
    private static final String OTHER = "nobody-" + UUID.randomUUID() + "@example.invalid";
    private static final String OLD = "correct-horse-1";
    private static final String NEW = "fresh-battery-2";
    private static final String SMTP_USER = "smtp-user-" + UUID.randomUUID();
    private static final String SMTP_PASSWORD = "smtp-secret-" + UUID.randomUUID();
    private static final Pattern CODE = Pattern.compile("(?m)^([0-9]{6})\\r?$");

    @TestConfiguration(proxyBeanMethods = false)
    static class LocalSmtpConfig {

        @Bean
        Path smtpCertificateDirectory() throws IOException {
            return Files.createTempDirectory("smtp-it-");
        }

        @Bean
        TestCertificate smtpCertificate(Path smtpCertificateDirectory) {
            return TestCertificate.create(smtpCertificateDirectory, "ip:127.0.0.1");
        }

        @Bean(destroyMethod = "close")
        LocalSmtpReceiver localSmtpReceiver(TestCertificate smtpCertificate, Path smtpCertificateDirectory)
                throws IOException {
            deleteRecursively(smtpCertificateDirectory); // 인증서는 메모리에 올렸으므로 임시 디렉터리를 바로 지운다.
            return new LocalSmtpReceiver(Mode.STARTTLS, smtpCertificate, SMTP_USER, SMTP_PASSWORD);
        }

        @Bean
        @Primary
        PasswordResetMailer smtpPasswordResetMailer(LocalSmtpReceiver receiver, TestCertificate smtpCertificate) {
            Duration timeout = Duration.ofSeconds(2);
            return new SmtpPasswordResetMailer(
                    new PasswordResetMailProperties(
                            true,
                            receiver.host(),
                            receiver.port(),
                            Security.STARTTLS,
                            SMTP_USER,
                            SMTP_PASSWORD,
                            "no-reply@agrihungry.test",
                            timeout,
                            timeout,
                            timeout),
                    smtpCertificate.clientSocketFactory());
        }

        private static void deleteRecursively(Path directory) throws IOException {
            try (Stream<Path> paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            }
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private LocalSmtpReceiver receiver;

    @BeforeEach
    void setUp() {
        redis.execute((RedisCallback<Object>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
        jdbc.update("DELETE FROM member_signup_consent");
        jdbc.update("DELETE FROM social_account");
        jdbc.update("DELETE FROM member");
        jdbc.update(
                "INSERT INTO member (email, password_hash, nickname, role, status, auth_version, created_at,"
                        + " updated_at) VALUES (?, ?, '메일재설정', 'USER', 'ACTIVE', 0, NOW(6), NOW(6))",
                EMAIL,
                passwordEncoder.encode(OLD));
        receiver.reset();
    }

    @Test
    @DisplayName("전달: A-10이 STARTTLS·인증 뒤 수신기로 코드를 보내고, 그 코드로 A-11·A-12를 거쳐 새 비밀번호로 로그인한다")
    void deliveredCodeCompletesReset(CapturedOutput output) throws Exception {
        assertThat(requestCode(EMAIL).getStatus()).isEqualTo(202);

        Received mail = receiver.await(10_000);
        assertThat(mail).isNotNull();
        assertThat(mail.recipients()).containsExactly(EMAIL);
        assertThat(receiver.events()).containsSubsequence("TLS", "AUTH", "MAIL").doesNotContain("AUTH-PLAINTEXT");
        String code = code(mail);

        MockHttpServletResponse verified = verify(EMAIL, code);
        assertThat(verified.getStatus()).isEqualTo(200);
        String token = JsonPath.read(verified.getContentAsString(), "$.resetToken");
        assertThat(reset(token, NEW).getStatus()).isEqualTo(204);
        assertThat(login(OLD).getStatus()).isEqualTo(401);
        assertThat(login(NEW).getStatus()).isEqualTo(200);
        assertSecretsAbsent(output, code);
    }

    @Test
    @DisplayName("대상이 아닌 이메일: 같은 202이고 수신기에는 연결조차 없다")
    void ineligibleSendsNothing() throws Exception {
        MockHttpServletResponse eligible = requestCode(EMAIL);
        assertThat(receiver.await(10_000)).isNotNull();
        int connections = receiver.connections();

        MockHttpServletResponse other = requestCode(OTHER);

        assertThat(other.getStatus()).isEqualTo(eligible.getStatus()).isEqualTo(202);
        assertThat(other.getContentAsString()).isEqualTo(eligible.getContentAsString());
        assertThat(receiver.await(1000)).isNull();
        assertThat(receiver.connections()).isEqualTo(connections);
    }

    @Test
    @DisplayName("서버가 본문을 거절(554): 같은 202, 그 코드는 무효화되어 A-11에서 쓸 수 없다")
    void rejectedDataRevokesCode(CapturedOutput output) throws Exception {
        receiver.fault(Fault.REJECT_DATA);

        MockHttpServletResponse rejected = requestCode(EMAIL);
        MockHttpServletResponse other = requestCode(OTHER);

        assertSame(rejected, other);
        String code = code(receiver.await(10_000));
        awaitRevoked();
        assertThat(errorCode(verify(EMAIL, code))).isEqualTo("RESET_CODE_INVALID");
        assertThat(output.getAll()).contains("password reset mail rejected", "reply=554");
        assertSecretsAbsent(output, code);
    }

    @Test
    @DisplayName("본문 전 거절(RCPT 550): 같은 202이고 발급 코드는 무효화된다. 인증 실패 등 다른 본문 전 실패는 어댑터 테스트가 같은 분류를 검증한다")
    void recipientRejectionRevokesCode(CapturedOutput output) throws Exception {
        receiver.fault(Fault.REJECT_RCPT);

        assertSame(requestCode(EMAIL), requestCode(OTHER));
        awaitRevoked();
        assertThat(receiver.await(500)).isNull();
        assertThat(output.getAll()).contains("reply=550");
        assertSecretsAbsent(output, null);
    }

    @Test
    @DisplayName("본문 전송 뒤 연결이 끊김(결과 불명): 같은 202이고 코드는 유지되어 A-11이 성공한다")
    void unknownOutcomeKeepsCode(CapturedOutput output) throws Exception {
        receiver.fault(Fault.DROP_AFTER_DATA);

        assertSame(requestCode(EMAIL), requestCode(OTHER));
        String code = code(receiver.await(10_000));
        awaitLog(output, "password reset mail outcome unknown");

        assertThat(revoked()).isFalse();
        assertThat(verify(EMAIL, code).getStatus()).isEqualTo(200);
        assertSecretsAbsent(output, code);
    }

    private static String code(Received mail) throws Exception {
        assertThat(mail).isNotNull();
        MimeMessage message = new MimeMessage(
                Session.getInstance(new Properties()),
                new ByteArrayInputStream(mail.data().getBytes(StandardCharsets.ISO_8859_1)));
        Matcher matcher = CODE.matcher((String) message.getContent());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static void assertSame(MockHttpServletResponse eligible, MockHttpServletResponse other) throws Exception {
        assertThat(eligible.getStatus()).isEqualTo(202);
        assertThat(other.getStatus()).isEqualTo(202);
        assertThat(eligible.getContentAsString()).isEqualTo(other.getContentAsString());
    }

    private static void assertSecretsAbsent(CapturedOutput output, String code) {
        assertThat(output.getAll()).doesNotContain(EMAIL, OTHER, SMTP_USER, SMTP_PASSWORD);
        if (code != null) {
            assertThat(output.getAll()).doesNotContainPattern("\\b" + code + "\\b");
        }
    }

    private void awaitLog(CapturedOutput output, String text) throws InterruptedException {
        for (int i = 0; i < 200 && !output.getAll().contains(text); i++) {
            Thread.sleep(50);
        }
        assertThat(output.getAll()).contains(text);
    }

    private void awaitRevoked() throws InterruptedException {
        for (int i = 0; i < 200 && !revoked(); i++) {
            Thread.sleep(50);
        }
        assertThat(revoked()).isTrue();
    }

    private boolean revoked() {
        return redis.keys("auth:pwreset:code:*").stream()
                .anyMatch(key -> "revoked".equals(redis.opsForHash().get(key, "codeMac")));
    }

    private static String errorCode(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.code");
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn()
                .getResponse();
    }

    private MockHttpServletResponse requestCode(String email) throws Exception {
        return perform(post("/api/v1/auth/password-reset/codes"), "{\"email\":\"" + email + "\"}");
    }

    private MockHttpServletResponse verify(String email, String code) throws Exception {
        return perform(
                post("/api/v1/auth/password-reset/verifications"),
                "{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
    }

    private MockHttpServletResponse reset(String token, String password) throws Exception {
        return perform(
                patch("/api/v1/auth/password-reset"),
                "{\"resetToken\":\"" + token + "\",\"newPassword\":\"" + password + "\"}");
    }

    private MockHttpServletResponse login(String password) throws Exception {
        return perform(post("/api/v1/auth/login"), "{\"email\":\"" + EMAIL + "\",\"password\":\"" + password + "\"}");
    }
}
