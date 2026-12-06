package com.agrihungry.price.load;

import org.springframework.boot.ExitCodeExceptionMapper;
import org.springframework.core.env.Environment;

/**
 * "적재만 하고 종료" 실행 방식(SCRUM-80, {@code app.price.load.exit-after-load=true}). 서비스 {@code app}을 내리지 않고 같은 이미지·같은 게이트·같은 적재 서비스·같은
 * 기록({@code started.json}/{@code result.json})으로 적재한 뒤 프로세스가 스스로 끝난다. 꺼져 있으면(기본) 이 클래스의 어떤 것도 동작에 관여하지 않는다.
 *
 * <p>이 방식으로 뜬 프로세스는 서비스 인스턴스 노릇을 하지 않는다.
 *
 * <ul>
 *   <li>HTTP 포트: {@link PriceLoadRunOnceEnvironment}가 {@code server.port}·{@code management.server.port}를 {@code -1}로 둔다.
 *   <li>{@code @Scheduled} 정리 작업·SSE 알림 스트림: {@code ConditionalOnServiceInstance}로 빈을 만들지 않는다.
 *   <li>DB 마이그레이션: {@link PriceLoadRunOnceConfiguration}이 Flyway를 검증만 하게 한다(스키마는 서비스 {@code app}이 관리).
 * </ul>
 *
 * <p>종료 코드({@code docs/verification/SCRUM-72-be-batch-load.md} 표): 성공 {@value #EXIT_SUCCEEDED}, 기동 실패·게이트 거부 {@value #EXIT_STARTUP_FAILED}(Boot
 * 기본), 입력 거부 {@code REJECTED} {@value #EXIT_REJECTED}, 실행 실패 {@code FAILED} {@value #EXIT_FAILED}.
 */
public final class PriceLoadRunOnce {

    public static final String EXIT_AFTER_LOAD_PROPERTY = "app.price.load.exit-after-load";

    public static final int EXIT_SUCCEEDED = 0;
    public static final int EXIT_STARTUP_FAILED = 1;
    public static final int EXIT_REJECTED = 2;
    public static final int EXIT_FAILED = 3;

    private PriceLoadRunOnce() {}

    /** 이 실행이 "적재만 하고 종료"로 요청됐는가. 값 검사는 {@link PriceLoadGate}가 하므로 여기서는 {@code true}만 참으로 본다. */
    public static boolean requested(Environment environment) {
        return "true".equalsIgnoreCase(environment.getProperty(EXIT_AFTER_LOAD_PROPERTY));
    }

    /** 적재 중 던져진 예외의 종료 코드. 원인 사슬에서 {@link PriceLoadException}을 찾고, 없으면 예상 못 한 실패로 본다. */
    static int exitCode(Throwable thrown) {
        for (Throwable each = thrown; each != null; each = each.getCause() == each ? null : each.getCause()) {
            if (each instanceof PriceLoadException load) {
                return load.isFailure() ? EXIT_FAILED : EXIT_REJECTED;
            }
        }
        return EXIT_FAILED;
    }

    static ExitCodeExceptionMapper exitCodeMapper() {
        return PriceLoadRunOnce::exitCode;
    }
}
