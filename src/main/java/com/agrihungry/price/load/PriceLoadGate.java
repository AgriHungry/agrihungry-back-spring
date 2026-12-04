package com.agrihungry.price.load;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import java.util.Locale;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * ML 배치 산출물 <b>검증용</b> 적재 경로의 스위치(SCRUM-72). 기본 꺼짐이며 꺼져 있으면 적재 빈이 하나도 만들어지지 않는다({@link PriceLoadConfiguration}). HTTP 경로는
 * 없다.
 *
 * <ul>
 *   <li>값은 {@code true}/{@code false}(대소문자 무시)만 받는다. 그 밖의 값은 기동 실패.
 *   <li>{@code true}는 {@code local}·{@code test} 프로필이 있고 {@code prod}가 없을 때만 허용한다. 서비스 적재의 ID·규칙 버전·배치 키 계약이 정해지지 않았다.
 *   <li>{@code true}면 적재하는 자료의 출처 선언({@value #DATA_ORIGIN_PROPERTY}=kamis|synthetic)이 필수이고, 같은 앱에서 조회 API를 켰다면 그 선언과 같아야
 *       한다. 선언일 뿐 검증이 아니며 이미 DB에 있는 행의 출처는 알 수 없다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class PriceLoadGate {

    public static final String ENABLED_PROPERTY = "app.price.load.enabled";

    public static final String DATA_ORIGIN_PROPERTY = "app.price.load.data-origin";

    /** 꺼져 있으면 {@code null}. */
    private final PriceDataOrigin dataOrigin;

    public PriceLoadGate(Environment environment) {
        PriceDataOrigin declared = null;
        if (isTrue(environment, ENABLED_PROPERTY)) {
            if (environment.matchesProfiles("prod") || !environment.acceptsProfiles(Profiles.of("local", "test"))) {
                throw new IllegalStateException(
                        ENABLED_PROPERTY + "=true는 검증용입니다(local 또는 test 프로필, prod 제외). 서비스 적재 계약이 정해지지 않았습니다.");
            }
            declared = PriceDataOrigin.fromConfig(DATA_ORIGIN_PROPERTY, environment.getProperty(DATA_ORIGIN_PROPERTY));
            if (isTrue(environment, PriceReadApiGate.ENABLED_PROPERTY)
                    && declared
                            != PriceDataOrigin.fromConfig(
                                    PriceReadApiGate.DATA_ORIGIN_PROPERTY,
                                    environment.getProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY))) {
                throw new IllegalStateException(
                        DATA_ORIGIN_PROPERTY + "와 " + PriceReadApiGate.DATA_ORIGIN_PROPERTY + " 선언이 다릅니다.");
            }
        }
        this.dataOrigin = declared;
    }

    PriceDataOrigin dataOrigin() {
        if (dataOrigin == null) {
            throw new IllegalStateException("가격 적재가 꺼져 있어 자료 출처 선언이 없습니다.");
        }
        return dataOrigin;
    }

    private static boolean isTrue(Environment environment, String property) {
        String raw = environment.getProperty(property);
        if (raw == null) {
            return false;
        }
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException(property + "는 true 또는 false여야 합니다: '" + raw + "'");
        };
    }
}
