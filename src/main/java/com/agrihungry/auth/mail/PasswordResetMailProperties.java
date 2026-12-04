package com.agrihungry.auth.mail;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 재설정 메일 SMTP 설정(SCRUM-26). 기본은 꺼짐이며 A-10은 503으로 닫힌다. 켜면 아래 값이 모두 있어야 기동한다. 공급자·발신 주소는 정해지지 않았으므로 기본값을 두지
 * 않는다. 검증 오류 메시지에는 설정 키 이름만 넣고 값(주소·비밀번호)은 넣지 않는다.
 *
 * @param enabled 명시적으로 켤 때만 SMTP 어댑터를 만든다.
 * @param host SMTP 서버 호스트. 인증서의 서버 이름과 대조한다.
 * @param port SMTP 포트. STARTTLS는 보통 587, 암묵적 TLS는 465.
 * @param security 전송 암호화. 평문은 선택지에 없다.
 * @param username SMTP 인증 사용자. 인증 없는 발송은 허용하지 않는다.
 * @param password SMTP 인증 비밀 값. 환경 변수로만 주입한다.
 * @param from 팀이 관리하는 발신 주소(봉투·헤더 모두).
 * @param connectTimeout TCP 연결 제한시간.
 * @param readTimeout 소켓 읽기 한 번의 대기 제한시간. 응답이나 발송 전체의 상한이 아니다.
 * @param writeTimeout 소켓 쓰기 한 번의 제한시간.
 */
@ConfigurationProperties(prefix = "app.password-reset.mail")
public record PasswordResetMailProperties(
        @DefaultValue("false") boolean enabled,
        String host,
        @DefaultValue("587") int port,
        @DefaultValue("starttls") Security security,
        String username,
        String password,
        String from,
        @DefaultValue("5s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        @DefaultValue("10s") Duration writeTimeout) {

    /** 설정값 하나의 상한. 발송 전체나 발송 스레드가 묶이는 시간의 상한은 아니다. */
    static final Duration MAX_TIMEOUT = Duration.ofSeconds(60);

    /**
     * 제한시간 하한. Jakarta Mail은 밀리초 정수를 받고 0을 "무한 대기"로 해석하므로, 1ms 미만(예: 1ns)은 {@link Duration#toMillis()}에서 0이
     * 되어 제한시간이 사라진다. 그래서 1ms 미만은 기동을 막는다.
     */
    static final Duration MIN_TIMEOUT = Duration.ofMillis(1);

    public enum Security {
        /** 평문 연결 후 STARTTLS를 요구한다. 서버가 지원하지 않으면 인증·발송 전에 실패한다. */
        STARTTLS,
        /** 연결부터 TLS(SMTPS). */
        SSL
    }

    /** 켜졌을 때 필요한 값을 검사한다. 문제가 있으면 키 이름만 담아 기동을 막는다. */
    PasswordResetMailProperties requireComplete() {
        List<String> problems = new ArrayList<>();
        if (isBlank(host)) {
            problems.add("host");
        }
        if (port < 1 || port > 65535) {
            problems.add("port");
        }
        if (security == null) {
            problems.add("security");
        }
        if (isBlank(username)) {
            problems.add("username");
        }
        if (isBlank(password)) {
            problems.add("password");
        }
        if (!isSingleAddress(from)) {
            problems.add("from");
        }
        checkTimeout("connect-timeout", connectTimeout, problems);
        checkTimeout("read-timeout", readTimeout, problems);
        checkTimeout("write-timeout", writeTimeout, problems);
        if (!problems.isEmpty()) {
            throw new IllegalStateException(
                    "app.password-reset.mail.enabled=true이면 다음 값이 필요하거나 잘못되었습니다: app.password-reset.mail."
                            + String.join(", app.password-reset.mail.", problems));
        }
        return this;
    }

    @Override
    public String toString() {
        // 기본 record toString은 비밀 값과 주소를 드러낸다.
        return "PasswordResetMailProperties[enabled=" + enabled + ", security=" + security + "]";
    }

    private static void checkTimeout(String key, Duration value, List<String> problems) {
        if (value == null || value.compareTo(MIN_TIMEOUT) < 0 || value.compareTo(MAX_TIMEOUT) > 0) {
            problems.add(key);
        }
    }

    private static boolean isSingleAddress(String value) {
        if (isBlank(value)) {
            return false;
        }
        try {
            InternetAddress[] parsed = InternetAddress.parse(value.trim(), true);
            if (parsed.length != 1) {
                return false;
            }
            parsed[0].validate();
            return parsed[0].getPersonal() == null;
        } catch (AddressException e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
