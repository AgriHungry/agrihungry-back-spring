package com.agrihungry.price.config;

import com.agrihungry.price.domain.PriceDataOrigin;
import java.util.Locale;
import java.util.Set;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 가격 조회 API(I-0~I-3) 활성화 스위치. <b>기본은 꺼짐</b>이며 개발·테스트 전용 opt-in이다.
 *
 * <p>현재 구현은 팀이 아직 확정하지 않은 운영 조합 목록·세부 매핑에 대해 설정으로 주입한 개발·테스트 전용 허용 목록
 * ({@code ConfiguredRegionItemAvailability}, 기본 빈 목록)에 기대고 있어 일반 공개 API로 내보낼 수 없다({@code docs/price/price-read-api.md} 0장). 켜도 계약 공백이 풀리지 않는다 — 격리된 개발·테스트에서 부분 구현을 검토할 수
 * 있게 할 뿐이다.
 *
 * <ul>
 *   <li>{@value #ENABLED_PROPERTY} 값이 없거나 {@code false}면 실제 조회 빈(컨트롤러·서비스·조합 규칙)을 만들지 않고, 같은 경로는 {@code
 *       PriceReadApiDisabledController}가 503 {@code PRICE_API_UNAVAILABLE}로 응답한다.
 *   <li>값은 {@code true}/{@code false}만 허용한다({@code yes}·{@code on} 등은 기동 실패). 조건 판정과 해석이 어긋나지 않게 하기 위함이다.
 *   <li>{@code true}는 {@code local} 또는 {@code test} 프로필이 활성이고 {@code prod} 프로필이 비활성일 때만 허용한다. 아니면 기동 실패.
 *   <li>{@code true}면 {@value #DATA_ORIGIN_PROPERTY}({@code kamis}·{@code synthetic})가 필수다. 응답 {@code source}가 이 선언을 따르며 기본값은 없다.
 *       꺼져 있으면 읽지 않는다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class PriceReadApiGate {

    public static final String ENABLED_PROPERTY = "app.price.read-api.enabled";

    public static final String DATA_ORIGIN_PROPERTY = "app.price.read-api.data-origin";

    static final Set<String> ALLOWED_PROFILES = Set.of("local", "test");

    /** 꺼져 있으면 {@code null}. */
    private final PriceDataOrigin dataOrigin;

    public PriceReadApiGate(Environment environment) {
        PriceDataOrigin declared = null;
        if (isEnabled(environment)) {
            if (environment.matchesProfiles("prod")
                    || !environment.acceptsProfiles(Profiles.of(ALLOWED_PROFILES.toArray(String[]::new)))) {
                throw new IllegalStateException(
                        ENABLED_PROPERTY
                                + "=true는 개발·테스트 전용입니다(local 또는 test 프로필, prod 제외). 가격 조회 API 계약 공백이 남아 있어 그 밖의 환경에서 켤 수 없습니다.");
            }
            declared = PriceDataOrigin.fromConfig(DATA_ORIGIN_PROPERTY, environment.getProperty(DATA_ORIGIN_PROPERTY));
        }
        this.dataOrigin = declared;
    }

    /** 켜진 API가 응답에 쓸 자료 출처 선언. 꺼져 있으면 쓸 곳이 없으므로 실패한다. */
    public PriceDataOrigin dataOrigin() {
        if (dataOrigin == null) {
            throw new IllegalStateException("가격 조회 API가 꺼져 있어 자료 출처 선언이 없습니다.");
        }
        return dataOrigin;
    }

    /**
     * 값이 없으면 꺼짐. {@code true}/{@code false}(대소문자 무시) 외의 값은 공백이 붙은 경우까지 거부한다. {@code @ConditionalOnProperty}가 같은 규칙(대소문자만
     * 무시)으로 판정하므로 두 해석이 어긋나지 않는다.
     */
    static boolean isEnabled(Environment environment) {
        String raw = environment.getProperty(ENABLED_PROPERTY);
        if (raw == null) {
            return false;
        }
        String value = raw.toLowerCase(Locale.ROOT);
        return switch (value) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException(ENABLED_PROPERTY + "는 true 또는 false여야 합니다: '" + raw + "'");
        };
    }
}
