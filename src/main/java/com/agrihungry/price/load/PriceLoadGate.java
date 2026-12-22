package com.agrihungry.price.load;

import com.agrihungry.price.config.PriceReadApiGate;
import com.agrihungry.price.domain.PriceDataOrigin;
import com.agrihungry.price.service.ServiceItemList;
import java.util.List;
import java.util.Locale;
import java.util.stream.StreamSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.ConfigurationPropertyState;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * ML 배치 산출물 적재 경로의 스위치(SCRUM-72). 기본 꺼짐이며 꺼져 있으면 적재 빈이 하나도 만들어지지 않는다({@link PriceLoadConfiguration}). HTTP 경로는 없다.
 * 이 게이트는 <b>적재 횟수를 세지 않는다</b>: 조건이 맞으면 몇 번이든 적재할 수 있고, 반복은 운영 절차(승인 값·실행 기록 확인)로 통제한다. 같은 입력의 재적재는
 * 무변경이고 값이 다른 입력은 {@code UNAPPROVED_ACTUAL_CHANGE}로 거부된다({@link ActualLoadService}).
 *
 * <ul>
 *   <li>값은 {@code true}/{@code false}(대소문자 무시)만 받는다. 그 밖의 값은 기동 실패.
 *   <li>{@code prod}가 아니면 {@code true}는 {@code local} 또는 {@code test} 프로필에서만 허용한다(검증용).
 *   <li>{@code prod}에서 {@code true}는 <b>일회성 적재</b>이며 다음을 모두 만족해야 한다. 하나라도 어기면 기동 실패:
 *       {@value #DATA_ORIGIN_PROPERTY}=kamis, {@value #PREDICTIONS_PROPERTY} 아래 설정은 없거나 v2 머리 {@value #MANIFEST_PROPERTY} 하나(값이 있음.
 *       몸통이 운영 참고용인지는 {@link PredictionLoadService}가 적재할 때 본다),
 *       {@value #ACTUAL_SCOPE_PROPERTY}={@value #SCOPE_SERVICE_LIST}, 저장소의 제공 목록이 {@code approved}, 운영에서 켜는 것이 의도임을 밝히는
 *       {@value #PRODUCTION_APPROVAL_PROPERTY}(적재를 승인한 날짜나 식별자).
 *   <li>{@code true}면 적재하는 자료의 출처 선언({@value #DATA_ORIGIN_PROPERTY}=kamis|synthetic)이 필수이고, 같은 앱에서 조회 API를 켰다면 그 선언과 같아야
 *       한다. 선언일 뿐 검증이 아니며 이미 DB에 있는 행의 출처는 알 수 없다.
 *   <li>{@value #EXIT_AFTER_LOAD_PROPERTY}=true("적재만 하고 종료", {@link PriceLoadRunOnce})는 {@value #ENABLED_PROPERTY}=true와 함께만 허용한다. 이 값은
 *       위 운영 조건을 바꾸지 않는다.
 *   <li>{@value #ACTUAL_SCOPE_PROPERTY}는 실측 적재 범위다. {@value #SCOPE_ALL}(없으면 기본, 표본 전체) 또는 {@value #SCOPE_SERVICE_LIST}(제공 목록의 활성 조합만).
 *       그 밖의 값은 기동 실패.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class PriceLoadGate {

    public static final String ENABLED_PROPERTY = "app.price.load.enabled";

    public static final String DATA_ORIGIN_PROPERTY = "app.price.load.data-origin";

    public static final String ACTUAL_SCOPE_PROPERTY = "app.price.load.actuals.scope";

    public static final String SCOPE_ALL = "all";

    public static final String SCOPE_SERVICE_LIST = "service-list";

    /** 예측 적재 설정의 접두어. */
    public static final String PREDICTIONS_PROPERTY = "app.price.load.predictions";

    /** {@code prod}가 허용하는 유일한 예측 적재 설정(v2 머리 경로). */
    public static final String MANIFEST_PROPERTY = "app.price.load.predictions.manifest";

    /** v2 머리와 함께 줄 수 없는 v1 실행 설정. */
    private static final List<String> LEGACY_PREDICTION_KEYS =
            List.of("artifact", "batch-key", "model-version", "generated-at", "intervals");

    public static final String PRODUCTION_APPROVAL_PROPERTY = "app.price.load.production-approval";

    /** 켜면 적재한 뒤 프로세스가 스스로 끝난다(SCRUM-80). 서비스용 일을 하지 않는다. {@link PriceLoadRunOnce}. */
    public static final String EXIT_AFTER_LOAD_PROPERTY = PriceLoadRunOnce.EXIT_AFTER_LOAD_PROPERTY;

    private static final int MAX_APPROVAL_LENGTH = 64;

    /** {@code prod}에서 켰으면 {@code true}. */
    private final boolean production;

    /** 꺼져 있으면 {@code null}. */
    private final PriceDataOrigin dataOrigin;

    /** 실측 적재 범위가 제공 목록일 때의 목록. 전체 범위이거나 꺼져 있으면 {@code null}. */
    private final ServiceItemList actualScopeList;

    /** {@code prod}에서 켰을 때의 승인 날짜·식별자. 그 밖에는 {@code null}(읽지 않는다). */
    private final String productionApproval;

    /** 적재 뒤 종료하는 실행이면 {@code true}. */
    private final boolean exitAfterLoad;

    /** 앱은 {@link ServiceItemList} 빈을 등록하지 않으므로 저장소의 목록을 읽는다. 빈은 테스트가 목록을 바꿔 넣는 자리다. */
    public PriceLoadGate(Environment environment, ObjectProvider<ServiceItemList> replacement) {
        PriceDataOrigin declared = null;
        ServiceItemList list = null;
        String approval = null;
        boolean production = false;
        boolean exitAfterLoad = isTrue(environment, EXIT_AFTER_LOAD_PROPERTY);
        if (exitAfterLoad && !isTrue(environment, ENABLED_PROPERTY)) {
            // 적재 빈이 없는 채로 서비스용 일만 빠진 프로세스가 아무것도 적재하지 않고 성공으로 끝나는 것을 막는다.
            throw new IllegalStateException(
                    EXIT_AFTER_LOAD_PROPERTY + "=true는 " + ENABLED_PROPERTY + "=true와 함께만 쓸 수 있습니다.");
        }
        if (isTrue(environment, ENABLED_PROPERTY)) {
            production = environment.matchesProfiles("prod");
            if (!production && !environment.acceptsProfiles(Profiles.of("local", "test"))) {
                throw new IllegalStateException(
                        ENABLED_PROPERTY + "=true는 local·test 프로필 또는 운영 조건을 갖춘 prod 프로필에서만 허용합니다.");
            }
            declared = PriceDataOrigin.fromConfig(DATA_ORIGIN_PROPERTY, environment.getProperty(DATA_ORIGIN_PROPERTY));
            boolean serviceListScope = isServiceListScope(environment);
            if (production) {
                if (declared != PriceDataOrigin.KAMIS) {
                    throw productionRefusal(DATA_ORIGIN_PROPERTY + "=kamis여야 합니다");
                }
                if (hasSetting(environment, PREDICTIONS_PROPERTY) && !isManifestOnly(environment)) {
                    throw productionRefusal(
                            PREDICTIONS_PROPERTY + ".* 예측 적재 설정은 " + MANIFEST_PROPERTY + " 하나만 줄 수 있습니다");
                }
                if (!serviceListScope) {
                    throw productionRefusal(ACTUAL_SCOPE_PROPERTY + "=" + SCOPE_SERVICE_LIST + "를 명시해야 합니다");
                }
                approval = approval(environment.getProperty(PRODUCTION_APPROVAL_PROPERTY));
            }
            if (serviceListScope) {
                list = replacement.getIfAvailable(ServiceItemList::bundled);
                if (production && list.approvalStatus() != ServiceItemList.ApprovalStatus.APPROVED) {
                    throw productionRefusal("제공 목록이 approval_status=approved여야 합니다: 목록 " + list.listVersion() + ", 상태 "
                            + list.approvalStatus().value());
                }
            }
            if (isTrue(environment, PriceReadApiGate.ENABLED_PROPERTY)
                    && declared
                            != PriceDataOrigin.fromConfig(
                                    PriceReadApiGate.DATA_ORIGIN_PROPERTY,
                                    environment.getProperty(PriceReadApiGate.DATA_ORIGIN_PROPERTY))) {
                throw new IllegalStateException(
                        DATA_ORIGIN_PROPERTY + "와 " + PriceReadApiGate.DATA_ORIGIN_PROPERTY + " 선언이 다릅니다.");
            }
        }
        this.production = production;
        this.dataOrigin = declared;
        this.actualScopeList = list;
        this.productionApproval = approval;
        this.exitAfterLoad = exitAfterLoad;
    }

    private static boolean isServiceListScope(Environment environment) {
        String raw = environment.getProperty(ACTUAL_SCOPE_PROPERTY);
        if (raw == null || raw.equals(SCOPE_ALL)) {
            return false;
        }
        if (raw.equals(SCOPE_SERVICE_LIST)) {
            return true;
        }
        throw new IllegalStateException(
                ACTUAL_SCOPE_PROPERTY + "는 " + SCOPE_ALL + " 또는 " + SCOPE_SERVICE_LIST + "여야 합니다: '" + raw + "'");
    }

    private static boolean isManifestOnly(Environment environment) {
        String manifest = environment.getProperty(MANIFEST_PROPERTY);
        return manifest != null
                && !manifest.isBlank()
                && LEGACY_PREDICTION_KEYS.stream()
                        .noneMatch(key -> hasSetting(environment, PREDICTIONS_PROPERTY + "." + key));
    }

    /**
     * 값이 비어 있어도 키가 있으면 있는 것으로 본다. 하위 키는 바인딩 결과가 아니라 존재 여부로 본다(밑줄 표기 환경 변수 포함,
     * {@link PriceReadApiGate}의 설정 주입 목록 검사와 같은 방식).
     */
    private static boolean hasSetting(Environment environment, String property) {
        ConfigurationPropertyName name = ConfigurationPropertyName.of(property);
        return environment.getProperty(property) != null
                || StreamSupport.stream(
                                ConfigurationPropertySources.get(environment).spliterator(), false)
                        .anyMatch(each -> each.containsDescendantOf(name) == ConfigurationPropertyState.PRESENT);
    }

    /** {@code true}/{@code false}는 켜기 값을 옮겨 적은 것일 수 있어 승인 값으로 받지 않는다. */
    private static String approval(String raw) {
        if (!PriceLoadInputs.isLabel(raw, MAX_APPROVAL_LENGTH)
                || raw.equalsIgnoreCase("true")
                || raw.equalsIgnoreCase("false")) {
            throw productionRefusal(PRODUCTION_APPROVAL_PROPERTY + "에 운영 적재를 승인한 날짜나 식별자(앞뒤 공백 없는 1~"
                    + MAX_APPROVAL_LENGTH + "자, true·false 제외)를 지정해야 합니다");
        }
        return raw;
    }

    private static IllegalStateException productionRefusal(String condition) {
        return new IllegalStateException("prod에서 " + ENABLED_PROPERTY + "=true의 조건이 맞지 않습니다: " + condition + ".");
    }

    boolean production() {
        return production;
    }

    ServiceItemList actualScopeList() {
        return actualScopeList;
    }

    boolean exitAfterLoad() {
        return exitAfterLoad;
    }

    String productionApproval() {
        return productionApproval;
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
