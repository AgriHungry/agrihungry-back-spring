package com.agrihungry.price.config;

import com.agrihungry.price.domain.PriceDataOrigin;
import java.util.Locale;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * 가격 조회 API(I-0~I-4) 활성화 스위치. <b>기본은 꺼짐</b>이다. 켜도 남은 계약 공백(서비스 적재 경로, {@code collectedAt} 등)은 풀리지 않는다
 * ({@code docs/price/price-read-api.md} 0장).
 *
 * <ul>
 *   <li>{@value #ENABLED_PROPERTY} 값이 없거나 {@code false}면 실제 조회 빈(컨트롤러·서비스·조합 규칙)을 만들지 않고, 같은 경로는 {@code
 *       PriceReadApiDisabledController}가 503 {@code PRICE_API_UNAVAILABLE}로 응답한다.
 *   <li>값은 {@code true}/{@code false}만 허용한다({@code yes}·{@code on} 등은 기동 실패). 조건 판정과 해석이 어긋나지 않게 하기 위함이다.
 *   <li>{@value #AVAILABILITY_SOURCE_PROPERTY}는 제공 목록의 출처다. {@code config}(없으면 기본, 설정 주입 허용 목록) 또는 {@code service-list}(저장소의 버전 관리
 *       목록). 그 밖의 값은 기동 실패.
 *   <li>{@code prod} 프로필에서 {@code true}는 출처가 {@code service-list}이고, {@value #DATA_ORIGIN_PROPERTY}가 {@code kamis}이며,
 *       {@value #CONFIGURED_REGIONS_PROPERTY} 아래 키가 하나도 없고 {@value #PREDICTION_INTERVAL_PROPERTY}가 없거나 {@value #PRODUCTION_PREDICTION_INTERVAL}일 때만 허용한다. 하나라도 어긋나면 기동 실패.
 *       목록 승인 상태({@code approved}) 검사는 목록을 읽는 {@code ServiceListRegionItemAvailability}가 한다.
 *   <li>{@code prod}가 아니면 {@code true}는 {@code local} 또는 {@code test} 프로필에서만 허용한다. 아니면 기동 실패.
 *   <li>{@code true}면 {@value #DATA_ORIGIN_PROPERTY}({@code kamis}·{@code synthetic})가 필수다. 응답 {@code source}가 이 선언을 따르며 기본값은 없다.
 *       꺼져 있으면 읽지 않는다.
 *   <li>{@value #PREDICTION_INTERVAL_PROPERTY}는 선택이며 I-4가 노출할 {@code prediction_interval} 라벨 하나다. 켜진 상태에서
 *       값이 없거나 {@code false}면 I-4 조회 컨트롤러를 만들지 않고 {@code PricePredictionDisabledController}가 503 {@code PRICE_API_UNAVAILABLE}로 응답하며 I-0~I-3은 그대로다. 저장할 수 없는 모양(빈 값·앞뒤 공백·20자 초과·제어 문자)은 기동 실패.
 *       기본값은 없다. 꺼져 있으면 읽지 않는다. {@code prod}에서는 {@value #PRODUCTION_PREDICTION_INTERVAL}만 받는다(운영 참고용 예측, SCRUM-122). 같은 값이 출하 관찰(SCRUM-118)의 예측도 켠다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class PriceReadApiGate {

    public static final String ENABLED_PROPERTY = "app.price.read-api.enabled";

    public static final String DATA_ORIGIN_PROPERTY = "app.price.read-api.data-origin";

    public static final String PREDICTION_INTERVAL_PROPERTY = "app.price.read-api.prediction-interval";

    /** {@code prod}에서 지정할 수 있는 유일한 간격 라벨. ML v2 머리의 {@code prediction_interval}과 같다. */
    public static final String PRODUCTION_PREDICTION_INTERVAL = "D1_D7_D14_D28";

    public static final String AVAILABILITY_SOURCE_PROPERTY = "app.price.read-api.availability.source";

    public static final String SOURCE_CONFIG = "config";

    public static final String SOURCE_SERVICE_LIST = "service-list";

    /** 설정 주입 허용 목록({@code ConfiguredRegionItemAvailability})의 키 접두어. */
    public static final String CONFIGURED_REGIONS_PROPERTY = "app.price.read-api.availability.regions";

    private static final String PRODUCTION_PROFILE = "prod";

    /** {@code price_prediction_result.prediction_interval} 컬럼 길이. */
    private static final int MAX_INTERVAL_LENGTH = 20;

    static final Set<String> DEVELOPMENT_PROFILES = Set.of("local", "test");

    /** 켜져 있고 {@code prod} 프로필이면 {@code true}. */
    private final boolean production;

    /** 꺼져 있으면 {@code null}. */
    private final PriceDataOrigin dataOrigin;

    /** 꺼져 있거나 I-4 간격 라벨을 지정하지 않았으면 {@code null}. */
    private final String predictionInterval;

    public PriceReadApiGate(Environment environment) {
        PriceDataOrigin declared = null;
        String interval = null;
        boolean prod = false;
        if (isEnabled(environment)) {
            prod = environment.matchesProfiles(PRODUCTION_PROFILE);
            if (!prod && !environment.acceptsProfiles(Profiles.of(DEVELOPMENT_PROFILES.toArray(String[]::new)))) {
                throw new IllegalStateException(
                        ENABLED_PROPERTY + "=true는 local·test 프로필 또는 운영 조건을 갖춘 prod 프로필에서만 허용합니다.");
            }
            String source = availabilitySource(environment);
            if (prod) {
                requireServiceList(environment, source);
            }
            declared = PriceDataOrigin.fromConfig(DATA_ORIGIN_PROPERTY, environment.getProperty(DATA_ORIGIN_PROPERTY));
            if (prod && declared != PriceDataOrigin.KAMIS) {
                throw productionRefusal(DATA_ORIGIN_PROPERTY + "=kamis여야 합니다");
            }
            interval = interval(environment.getProperty(PREDICTION_INTERVAL_PROPERTY));
            if (prod && interval != null && !interval.equals(PRODUCTION_PREDICTION_INTERVAL)) {
                throw productionRefusal(
                        PREDICTION_INTERVAL_PROPERTY + "는 " + PRODUCTION_PREDICTION_INTERVAL + "만 지정할 수 있습니다");
            }
        }
        this.production = prod;
        this.dataOrigin = declared;
        this.predictionInterval = interval;
    }

    /** 없으면 {@value #SOURCE_CONFIG}. 대소문자·공백까지 정확히 두 값만 받는다. */
    private static String availabilitySource(Environment environment) {
        String raw = environment.getProperty(AVAILABILITY_SOURCE_PROPERTY);
        if (raw == null) {
            return SOURCE_CONFIG;
        }
        if (!raw.equals(SOURCE_CONFIG) && !raw.equals(SOURCE_SERVICE_LIST)) {
            throw new IllegalStateException(AVAILABILITY_SOURCE_PROPERTY + "는 " + SOURCE_CONFIG + " 또는 "
                    + SOURCE_SERVICE_LIST + "여야 합니다: '" + raw + "'");
        }
        return raw;
    }

    private static void requireServiceList(Environment environment, String source) {
        if (!source.equals(SOURCE_SERVICE_LIST)) {
            throw productionRefusal(AVAILABILITY_SOURCE_PROPERTY + "=" + SOURCE_SERVICE_LIST + "여야 합니다");
        }
        // 값이 비어 있어도 키가 있으면 거부한다. 하위 키는 바인딩 결과가 아니라 존재 여부로 본다.
        // 밑줄 표기 환경 변수(APP_PRICE_READ_API_AVAILABILITY_REGIONS_<코드>)는 Map 바인딩의 키로는 잡히지 않는다.
        ConfigurationPropertyName regions = ConfigurationPropertyName.of(CONFIGURED_REGIONS_PROPERTY);
        boolean configured = environment.getProperty(CONFIGURED_REGIONS_PROPERTY) != null
                || StreamSupport.stream(
                                ConfigurationPropertySources.get(environment).spliterator(), false)
                        .anyMatch(each -> each.containsDescendantOf(regions) == ConfigurationPropertyState.PRESENT);
        if (configured) {
            throw productionRefusal(CONFIGURED_REGIONS_PROPERTY + ".* 설정 주입 허용 목록이 없어야 합니다");
        }
    }

    private static IllegalStateException productionRefusal(String condition) {
        return new IllegalStateException("prod에서 " + ENABLED_PROPERTY + "=true의 조건이 맞지 않습니다: " + condition + ".");
    }

    /** 가격 조회 API(I-0~I-3)가 켜졌는지. 꺼져 있으면 조회 빈({@code PriceQueryService}·제공 목록)이 없다. 출하 관찰(SCRUM-118)이 시세 조합 여부를 정할 때 쓴다. */
    public boolean enabled() {
        return dataOrigin != null;
    }

    /** I-4가 켜졌는지(가격 조회 API가 켜졌고 간격 라벨을 지정했다). */
    public boolean predictionEnabled() {
        return predictionInterval != null;
    }

    /** 가격 조회 API가 {@code prod} 프로필에서 켜졌는지. */
    public boolean production() {
        return production;
    }

    /** I-4가 노출할 간격 라벨. 저장값과 정확히(대소문자 구분) 비교한다. 지정하지 않았으면 I-4 조회 컨트롤러가 없으므로 부를 곳이 없다. */
    public String predictionInterval() {
        if (predictionInterval == null) {
            throw new IllegalStateException(PREDICTION_INTERVAL_PROPERTY + " 선언이 없습니다.");
        }
        return predictionInterval;
    }

    /** 없거나 {@code false}는 미지정({@code @ConditionalOnProperty}의 판정과 같다). */
    private static String interval(String raw) {
        if (raw == null || raw.equalsIgnoreCase("false")) {
            return null;
        }
        if (raw.isEmpty()
                || !raw.equals(raw.strip())
                || raw.codePointCount(0, raw.length()) > MAX_INTERVAL_LENGTH
                || raw.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalStateException(PREDICTION_INTERVAL_PROPERTY + "는 앞뒤 공백 없는 1~" + MAX_INTERVAL_LENGTH
                    + "자 라벨이어야 합니다: '" + raw + "'");
        }
        return raw;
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
